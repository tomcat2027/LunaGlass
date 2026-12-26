package com.auramusic.tv.feature.library

import androidx.compose.ui.graphics.Color
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import com.auramusic.tv.core.audio.effects.AcousticEffectController
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.audio.processor.LowFreqBeatProcessor
import com.auramusic.tv.core.data.db.AlbumSummary
import com.auramusic.tv.core.data.db.PlaylistDao
import com.auramusic.tv.core.data.db.TrackDao
import com.auramusic.tv.core.data.db.TrackEntity
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.prefs.UserSettings
import com.auramusic.tv.core.data.repository.MusicRepository
import com.auramusic.tv.core.design.components.AmbientPalette
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED

/**
 * JVM tests for [LibraryViewModel] state logic. The ViewModel is Unsafe-allocated (init skipped),
 * a test scope replaces viewModelScope, and the engine/repository are wired with the few fields
 * each scenario needs. Preference/DataStore persistence is outside the scope of these tests.
 */
class LibraryViewModelTest {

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
    }

    private class TestScope {
        val errors = CopyOnWriteArrayList<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error -> errors += error }
        )
    }

    private class EngineFake {
        val state = MutableStateFlow(PlaybackState())
        var playCalls = 0
        val engine: AuraPlaybackEngine = Reflect.allocate(AuraPlaybackEngine::class.java) as AuraPlaybackEngine

        init {
            val player = Proxy.newProxyInstance(
                ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)
            ) { _, method, _ ->
                when (method.name) {
                    "play" -> {
                        playCalls++
                        null
                    }
                    "setMediaItems", "prepare", "setPlayWhenReady", "setVolume",
                    "pause", "release" -> null
                    "getPlayerError" -> null
                    "getVolume" -> 1f
                    "isPlaying" -> false
                    "getCurrentPosition", "getDuration" -> 0L
                    "getCurrentMediaItemIndex" -> 0
                    "hasNextMediaItem", "hasPreviousMediaItem" -> false
                    "toString" -> "FakeExoPlayer"
                    "hashCode" -> 0
                    "equals" -> false
                    else -> null
                }
            } as ExoPlayer
            Reflect.setField(engine, "scope", CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
            Reflect.setField(engine, "beatProcessor", LowFreqBeatProcessor())
            Reflect.setField(engine, "effectController", AcousticEffectController())
            Reflect.setField(engine, "_playbackState", state)
            Reflect.setField(engine, "playbackState", state.asStateFlow())
            Reflect.setField(engine, "currentQueue", mutableListOf<AudioTrack>())
            Reflect.setField(engine, "replayGainEnabled", true)
            Reflect.setField(engine, "gaplessEnabled", true)
            Reflect.setField(engine, "consecutiveErrors", 0)
            Reflect.setField(engine, "exoPlayer\$delegate", lazyOf(player))
            Reflect.setField(engine, "mediaItemFactory", { track: AudioTrack ->
                MediaItem.Builder().setMediaId(track.id).build()
            })
        }
    }

    private class Harness {
        val testScope = TestScope()
        val engineFake = EngineFake()
        val repository: MusicRepository = Reflect.allocate(MusicRepository::class.java) as MusicRepository
        val vm: LibraryViewModel = Reflect.allocate(LibraryViewModel::class.java) as LibraryViewModel
        val search = MutableStateFlow("")
        val selectedSource = MutableStateFlow<String?>(null)
        val focusedPalette = MutableStateFlow(AmbientPalette())
        val selectedAlbum = MutableStateFlow<AlbumSummary?>(null)
        val selectedAlbumTracks = MutableStateFlow<List<AudioTrack>>(emptyList())

        init {
            Reflect.setField(vm, "testScope", testScope.scope)
            Reflect.setField(vm, "repository", repository)
            Reflect.setField(vm, "playbackEngine", engineFake.engine)
            setFlow("_searchQuery", "searchQuery", search)
            setFlow("_selectedSourceId", "selectedSourceId", selectedSource)
            setFlow("_focusedPalette", "focusedPalette", focusedPalette)
            setFlow("_selectedAlbum", "selectedAlbum", selectedAlbum)
            setFlow("_selectedAlbumTracks", "selectedAlbumTracks", selectedAlbumTracks)
            Reflect.setField(vm, "paletteDebounceJob", null)
            Reflect.setField(vm, "albumJob", null)
        }

        private fun <T> setFlow(privateName: String, publicName: String, flow: MutableStateFlow<T>) {
            Reflect.setField(vm, privateName, flow)
            Reflect.setField(vm, publicName, flow.asStateFlow())
        }

        fun close() {
            testScope.scope.cancel()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> proxy(type: Class<T>, handler: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            when (method.name) {
                "toString" -> "Proxy${type.simpleName}"
                "hashCode" -> System.identityHashCode(type)
                "equals" -> false
                else -> handler(method.name, args ?: emptyArray())
            }
        } as T

    private fun audio(
        id: String,
        title: String = "Title $id",
        sourceType: SourceType = SourceType.LOCAL
    ) = AudioTrack(
        id = id,
        sourceId = "src-1",
        sourceType = sourceType,
        filePath = "folder/$id.flac",
        streamUri = "file:///$id",
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = 10_000L
    )

    private fun dbTrack(id: String, title: String = "Title $id") = TrackEntity(
        id = id,
        sourceId = "src-1",
        sourceType = "LOCAL",
        filePath = "folder/$id.flac",
        parentFolder = "folder",
        streamUri = "file:///$id",
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = 10_000L
    )

    private fun album(name: String, artist: String = "Artist $name") = AlbumSummary(
        album = name,
        artist = artist,
        coverUri = null,
        trackCount = 1,
        codec = "FLAC",
        sourceType = "LOCAL",
        firstTrackId = "t-$name"
    )

    private fun fakePreferences(settings: UserSettings): AppPreferences {
        val prefs = Reflect.allocate(AppPreferences::class.java) as AppPreferences
        Reflect.setField(prefs, "settingsFlow", MutableStateFlow(settings))
        return prefs
    }

    private fun executingTransactionRunner(): Any {
        val runner = Class.forName("com.auramusic.tv.core.data.scanner.SyncTransactionRunner")
        return Proxy.newProxyInstance(runner.classLoader, arrayOf(runner)) { _, method, args ->
            when (method.name) {
                "run" -> {
                    val block = args[0] as Function1<Continuation<Any?>, Any?>
                    var result: Any? = null
                    var failure: Throwable? = null
                    val continuation = object : Continuation<Any?> {
                        override val context = EmptyCoroutineContext
                        override fun resumeWith(resume: Result<Any?>) {
                            resume.onSuccess { result = it }.onFailure { failure = it }
                        }
                    }
                    val direct = block.invoke(continuation)
                    if (direct !== COROUTINE_SUSPENDED) result = direct
                    failure?.let { throw it }
                    result
                }
                "toString" -> "ExecutingRunner"
                "hashCode" -> 0
                "equals" -> false
                else -> null
            }
        }
    }

    private fun expectedPalette(summary: AlbumSummary): AmbientPalette {
        val hash = summary.album.hashCode() * 31 + summary.artist.hashCode()
        val huePrimary = ((hash and 0xFF) / 255f) * 360f
        val hueSecondary = (huePrimary + 42f) % 360f
        return AmbientPalette(
            primary = Color.hsl(huePrimary, 0.48f, 0.28f),
            secondary = Color.hsl(hueSecondary, 0.42f, 0.20f),
            accent = Color.hsl(huePrimary, 0.62f, 0.46f)
        )
    }

    // region search editing

    @Test
    fun `appendSearchChar caps the query at 24 characters even for multi char input`() {
        val harness = Harness()
        try {
            repeat(24) { harness.vm.appendSearchChar("a") }
            assertEquals(24, harness.vm.searchQuery.value.length)
            harness.vm.appendSearchChar("b")
            assertEquals(24, harness.vm.searchQuery.value.length)

            harness.vm.clearSearch()
            harness.vm.appendSearchChar("")
            assertEquals("", harness.vm.searchQuery.value)

            repeat(23) { harness.vm.appendSearchChar("a") }
            harness.vm.appendSearchChar("xyz")
            assertEquals(24, harness.vm.searchQuery.value.length)
            assertEquals("a".repeat(23) + "x", harness.vm.searchQuery.value)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `backspaceSearch removes one character and tolerates an empty query`() {
        val harness = Harness()
        try {
            harness.vm.backspaceSearch()
            assertEquals("", harness.vm.searchQuery.value)

            harness.vm.appendSearchChar("a")
            harness.vm.appendSearchChar("b")
            harness.vm.backspaceSearch()
            assertEquals("a", harness.vm.searchQuery.value)
            harness.vm.backspaceSearch()
            assertEquals("", harness.vm.searchQuery.value)
            harness.vm.backspaceSearch()
            assertEquals("", harness.vm.searchQuery.value)

            harness.vm.appendSearchChar("z")
            harness.vm.clearSearch()
            assertEquals("", harness.vm.searchQuery.value)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `selectSourceFilter updates the selected source id`() {
        val harness = Harness()
        try {
            harness.vm.selectSourceFilter("s1")
            assertEquals("s1", harness.vm.selectedSourceId.value)
            harness.vm.selectSourceFilter(null)
            assertNull(harness.vm.selectedSourceId.value)
        } finally {
            harness.close()
        }
    }

    // endregion

    // region albums

    @Test
    fun `openAlbumDetail loads tracks and close clears the selection`() {
        val harness = Harness()
        try {
            val a = album("A")
            val b = album("B")
            val aTracks = listOf(dbTrack("a1"), dbTrack("a2"))
            val bTracks = listOf(dbTrack("b1"))
            Reflect.setField(
                harness.repository,
                "trackDao",
                proxy(TrackDao::class.java) { name, args ->
                    when (name) {
                        "getTracksByAlbum" -> when (args[0] as String) {
                            "A" -> aTracks
                            "B" -> bTracks
                            else -> emptyList<TrackEntity>()
                        }
                        else -> error("unexpected TrackDao.$name")
                    }
                }
            )

            harness.vm.openAlbumDetail(a)
            assertEquals(a, harness.vm.selectedAlbum.value)
            assertEquals(listOf("a1", "a2"), harness.vm.selectedAlbumTracks.value.map { it.id })

            harness.vm.openAlbumDetail(b)
            assertEquals(b, harness.vm.selectedAlbum.value)
            assertEquals(listOf("b1"), harness.vm.selectedAlbumTracks.value.map { it.id })

            harness.vm.closeAlbumDetail()
            assertNull(harness.vm.selectedAlbum.value)
            assertTrue(harness.vm.selectedAlbumTracks.value.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `onAlbumFocused debounces and computes the palette of the last album`() {
        val harness = Harness()
        try {
            val first = album("First Album", "Artist A")
            val second = album("Second Album", "Artist B")
            harness.vm.onAlbumFocused(first)
            harness.vm.onAlbumFocused(second)

            Thread.sleep(320)

            assertEquals(expectedPalette(second), harness.vm.focusedPalette.value)
        } finally {
            harness.close()
        }
    }

    // endregion

    // region playback actions

    @Test
    fun `playTrackList ignores empty input and clamps the start index`() {
        val harness = Harness()
        try {
            var opened = 0
            harness.vm.playTrackList(emptyList(), 0) { opened++ }
            assertEquals(0, opened)
            assertTrue(harness.engineFake.state.value.queue.isEmpty())

            val tracks = listOf(audio("a"), audio("b"))
            harness.vm.playTrackList(tracks, 99) { opened++ }
            assertEquals(1, opened)
            assertEquals(listOf("a", "b"), harness.engineFake.state.value.queue.map { it.id })
            assertEquals(1, harness.engineFake.state.value.currentIndex)
            assertEquals("b", harness.engineFake.state.value.currentTrack?.id)

            harness.vm.playTrackList(tracks, -5) { opened++ }
            assertEquals(2, opened)
            assertEquals(0, harness.engineFake.state.value.currentIndex)
            assertEquals("a", harness.engineFake.state.value.currentTrack?.id)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `randomWalk starts a queue only when tracks are returned`() {
        val harness = Harness()
        try {
            var randomTracks = emptyList<TrackEntity>()
            val limits = CopyOnWriteArrayList<Int>()
            Reflect.setField(
                harness.repository,
                "trackDao",
                proxy(TrackDao::class.java) { name, args ->
                    when (name) {
                        "getRandomTracks" -> {
                            limits += args[0] as Int
                            randomTracks
                        }
                        else -> error("unexpected TrackDao.$name")
                    }
                }
            )
            var opened = 0
            harness.vm.randomWalk { opened++ }
            assertEquals(0, opened)
            assertTrue(harness.engineFake.state.value.queue.isEmpty())

            randomTracks = listOf(dbTrack("a"), dbTrack("b"))
            harness.vm.randomWalk { opened++ }
            assertEquals(1, opened)
            assertEquals(listOf("a", "b"), harness.engineFake.state.value.queue.map { it.id })
            assertEquals(0, harness.engineFake.state.value.currentIndex)
            assertEquals(listOf(50, 50), limits.toList())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `playPlaylist ignores empty playlists and plays non empty ones`() {
        val harness = Harness()
        try {
            var tracks = emptyList<TrackEntity>()
            Reflect.setField(
                harness.repository,
                "playlistDao",
                proxy(PlaylistDao::class.java) { name, args ->
                    when (name) {
                        "getTracksForPlaylist" -> {
                            assertEquals("p1", args[0])
                            tracks
                        }
                        else -> error("unexpected PlaylistDao.$name")
                    }
                }
            )
            var opened = 0
            harness.vm.playPlaylist("p1") { opened++ }
            assertEquals(0, opened)
            assertTrue(harness.engineFake.state.value.queue.isEmpty())

            tracks = listOf(dbTrack("a"))
            harness.vm.playPlaylist("p1") { opened++ }
            assertEquals(1, opened)
            assertEquals(listOf("a"), harness.engineFake.state.value.queue.map { it.id })
            assertEquals(0, harness.engineFake.state.value.currentIndex)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `continueListening plays the current track without touching the repository`() {
        val harness = Harness()
        try {
            val current = audio("current")
            harness.engineFake.state.value = PlaybackState(
                currentTrack = current, queue = listOf(current), currentIndex = 0
            )
            var opened = 0
            harness.vm.continueListening { opened++ }

            assertEquals(1, opened)
            assertEquals(1, harness.engineFake.playCalls)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `continueListening restores the saved session with its index and position`() {
        val harness = Harness()
        try {
            val a = dbTrack("a")
            val b = dbTrack("b")
            Reflect.setField(
                harness.repository,
                "preferences",
                fakePreferences(
                    UserSettings(
                        lastQueueTrackIds = listOf("a", "b"),
                        lastTrackId = "b",
                        lastPositionMs = 1_234L
                    )
                )
            )
            Reflect.setField(
                harness.repository,
                "trackDao",
                proxy(TrackDao::class.java) { name, args ->
                    when (name) {
                        "getTracksByIds" -> (args[0] as List<*>).mapNotNull { id ->
                            listOf(a, b).firstOrNull { it.id == id }
                        }
                        else -> error("unexpected TrackDao.$name")
                    }
                }
            )
            var opened = 0
            harness.vm.continueListening { opened++ }

            assertEquals(1, opened)
            assertEquals(listOf("a", "b"), harness.engineFake.state.value.queue.map { it.id })
            assertEquals(1, harness.engineFake.state.value.currentIndex)
            assertEquals("b", harness.engineFake.state.value.currentTrack?.id)
            assertEquals(1_234L, harness.engineFake.state.value.positionMs)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `continueListening falls back to a random walk when there is no saved session`() {
        val harness = Harness()
        try {
            val tracks = listOf(dbTrack("a"), dbTrack("b"))
            Reflect.setField(
                harness.repository,
                "preferences",
                fakePreferences(UserSettings())
            )
            Reflect.setField(
                harness.repository,
                "trackDao",
                proxy(TrackDao::class.java) { name, _ ->
                    when (name) {
                        "getRandomTracks" -> tracks
                        else -> error("unexpected TrackDao.$name")
                    }
                }
            )
            var opened = 0
            harness.vm.continueListening { opened++ }

            assertEquals(1, opened)
            assertEquals(listOf("a", "b"), harness.engineFake.state.value.queue.map { it.id })
            assertEquals(0, harness.engineFake.state.value.currentIndex)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `deletePlaylist executes both deletes inside the transaction runner`() {
        val harness = Harness()
        try {
            val operations = CopyOnWriteArrayList<String>()
            Reflect.setField(
                harness.repository,
                "playlistDao",
                proxy(PlaylistDao::class.java) { name, _ ->
                    when (name) {
                        "deleteRefs" -> {
                            operations += "deleteRefs"
                            Unit
                        }
                        "deletePlaylist" -> {
                            operations += "deletePlaylist"
                            Unit
                        }
                        else -> error("unexpected PlaylistDao.$name")
                    }
                }
            )
            Reflect.setField(harness.repository, "transactionRunner", executingTransactionRunner())

            harness.vm.deletePlaylist("p1")

            assertEquals(listOf("deleteRefs", "deletePlaylist"), operations.toList())
        } finally {
            harness.close()
        }
    }

    // endregion
}
