package com.auramusic.tv.feature.player

import androidx.compose.ui.graphics.Color
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import com.auramusic.tv.core.audio.effects.AcousticEffectController
import com.auramusic.tv.core.audio.model.AcousticPreset
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.LyricLine
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.audio.processor.LowFreqBeatProcessor
import com.auramusic.tv.core.data.db.HistoryDao
import com.auramusic.tv.core.data.db.PlaybackHistoryEntity
import com.auramusic.tv.core.data.db.TrackDao
import com.auramusic.tv.core.data.db.TrackEntity
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.prefs.UserSettings
import com.auramusic.tv.core.data.repository.MusicRepository
import com.auramusic.tv.core.data.scanner.LibrarySyncManager
import com.auramusic.tv.core.design.components.AmbientPalette
import com.auramusic.tv.core.webserver.AuraWebServer
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

/**
 * JVM tests for [PlayerViewModel]'s state logic. The ViewModel is allocated without running its
 * init block, a test scope replaces viewModelScope, and Unsafe-allocated engine/repository/
 * preferences/web-server objects are wired with just the fields each scenario needs.
 * Preference writes need an Android DataStore and fail inside the injected scope's exception
 * handler; the tests assert the engine/state side effects instead.
 */
class PlayerViewModelTest {

    @get:Rule
    val temp = TemporaryFolder()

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

        fun invoke(target: Any, name: String, vararg args: Any?) {
            val method = target.javaClass.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            method.isAccessible = true
            method.invoke(target, *args)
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
        val beat = LowFreqBeatProcessor()
        val engine: AuraPlaybackEngine = Reflect.allocate(AuraPlaybackEngine::class.java) as AuraPlaybackEngine

        init {
            val player = Proxy.newProxyInstance(
                ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "setVolume", "setPauseAtEndOfMediaItems", "setPlayWhenReady", "setMediaItems",
                    "prepare", "play", "pause", "release", "seekTo" -> null
                    "getVolume" -> 1f
                    "isPlaying" -> false
                    "getPlayerError" -> null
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
            Reflect.setField(engine, "beatProcessor", beat)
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

    private inner class Harness(settings: UserSettings = UserSettings()) {
        val testScope = TestScope()
        val engineFake = EngineFake()
        val state = engineFake.state
        val settingsFlow = MutableStateFlow(settings)
        val repository: MusicRepository = Reflect.allocate(MusicRepository::class.java) as MusicRepository
        val webServerToggle = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        val vm: PlayerViewModel = Reflect.allocate(PlayerViewModel::class.java) as PlayerViewModel
        val preferences: AppPreferences = Reflect.allocate(AppPreferences::class.java) as AppPreferences

        init {
            Reflect.setField(preferences, "settingsFlow", settingsFlow)
            val webServer = Reflect.allocate(AuraWebServer::class.java) as AuraWebServer
            Reflect.setField(webServer, "remoteImmersiveToggle", webServerToggle.asSharedFlow())

            Reflect.setField(vm, "testScope", testScope.scope)
            Reflect.setField(vm, "playbackEngine", engineFake.engine)
            Reflect.setField(vm, "repository", repository)
            Reflect.setField(vm, "preferences", preferences)
            Reflect.setField(vm, "webServer", webServer)
            Reflect.setField(vm, "playbackState", state.asStateFlow())
            Reflect.setField(vm, "beatEnergy", engineFake.beat.beatEnergy)
            Reflect.setField(vm, "pairingUrl", MutableStateFlow("").asStateFlow())
            Reflect.setField(vm, "settings", settingsFlow.asStateFlow())
            setFlow("_lyrics", "lyrics", MutableStateFlow<List<LyricLine>>(emptyList()))
            setFlow("_ambientPalette", "ambientPalette", MutableStateFlow(AmbientPalette()))
            setFlow("_isImmersive", "isImmersive", MutableStateFlow(false))
            setFlow("_isDrawerOpen", "isDrawerOpen", MutableStateFlow(false))
            setFlow("_drawerTab", "drawerTab", MutableStateFlow(PlayerDrawerTab.QUEUE))
            setFlow("_sleepTimerMinutes", "sleepTimerMinutes", MutableStateFlow<Int?>(null))
            setFlow("_queueActionMessage", "queueActionMessage", MutableStateFlow<String?>(null))
            Reflect.setField(vm, "activeLyricIndex", MutableStateFlow(-1).asStateFlow())
            Reflect.setField(vm, "immersiveJob", null)
            Reflect.setField(vm, "sleepJob", null)
            Reflect.setField(vm, "lyricsFetchJob", null)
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

    private fun track(
        id: String,
        embeddedLyrics: String? = null,
        lyricUri: String? = null,
        sourceType: SourceType = SourceType.LOCAL,
        fallbackColor: Long = 0xFF112233,
        favorite: Boolean = false
    ) = AudioTrack(
        id = id,
        sourceId = "src-1",
        sourceType = sourceType,
        filePath = "folder/$id.flac",
        streamUri = "file:///$id",
        title = "Title $id",
        artist = "Artist",
        album = "Album",
        durationMs = 10_000L,
        embeddedLyrics = embeddedLyrics,
        lyricUri = lyricUri,
        isFavorite = favorite,
        fallbackPrimaryColor = fallbackColor,
        fallbackSecondaryColor = 0xFF445566,
        fallbackAccentColor = 0xFF778899
    )

    private fun awaitUntil(timeoutMs: Long = 3_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue("condition was not met within ${timeoutMs}ms", condition())
    }

    private fun noopTransactionRunner(): Any {
        val runner = Class.forName("com.auramusic.tv.core.data.scanner.SyncTransactionRunner")
        return Proxy.newProxyInstance(runner.classLoader, arrayOf(runner)) { _, method, _ ->
            when (method.name) {
                "run" -> Unit
                "toString" -> "NoopRunner"
                "hashCode" -> 0
                "equals" -> false
                else -> null
            }
        }
    }

    // region pure cycle helpers

    @Test
    fun `immersive timeout cycles 12 15 30`() {
        assertEquals(15, nextImmersiveTimeoutSec(12))
        assertEquals(30, nextImmersiveTimeoutSec(15))
        assertEquals(12, nextImmersiveTimeoutSec(30))
        assertEquals(12, nextImmersiveTimeoutSec(0))
        assertEquals(12, nextImmersiveTimeoutSec(99))
    }

    @Test
    fun `sleep timer cycles off 15 30 60`() {
        assertEquals(15, nextSleepTimerMinutes(null))
        assertEquals(30, nextSleepTimerMinutes(15))
        assertEquals(60, nextSleepTimerMinutes(30))
        assertNull(nextSleepTimerMinutes(60))
        assertNull(nextSleepTimerMinutes(45))
    }

    // endregion

    // region drawer / immersive

    @Test
    fun `drawer and immersive state transitions manage the timer`() {
        val harness = Harness(UserSettings(immersiveTimeoutSec = 30))
        try {
            harness.vm.openDrawer(PlayerDrawerTab.ACOUSTIC)
            assertEquals(PlayerDrawerTab.ACOUSTIC, harness.vm.drawerTab.value)
            assertTrue(harness.vm.isDrawerOpen.value)
            assertFalse(harness.vm.isImmersive.value)
            assertNull(Reflect.getField(harness.vm, "immersiveJob"))

            harness.vm.selectDrawerTab(PlayerDrawerTab.QUICK_SETTINGS)
            assertEquals(PlayerDrawerTab.QUICK_SETTINGS, harness.vm.drawerTab.value)

            harness.vm.closeDrawer()
            assertFalse(harness.vm.isDrawerOpen.value)
            assertNull(harness.vm.queueActionMessage.value)
            val timer = Reflect.getField(harness.vm, "immersiveJob") as kotlinx.coroutines.Job
            assertTrue(timer.isActive)

            harness.vm.onUserInteraction()
            assertFalse(harness.vm.isImmersive.value)
            assertFalse(timer.isActive)
            val restarted = Reflect.getField(harness.vm, "immersiveJob") as kotlinx.coroutines.Job
            assertTrue(restarted.isActive)

            harness.vm.openDrawer(PlayerDrawerTab.QUEUE)
            assertFalse(restarted.isActive)
            assertNull(Reflect.getField(harness.vm, "immersiveJob")?.let {
                (it as kotlinx.coroutines.Job).takeIf { job -> job.isActive }
            })
        } finally {
            harness.close()
        }
    }

    @Test
    fun `updatePalette publishes the given palette`() {
        val harness = Harness()
        try {
            val palette = AmbientPalette(primary = Color(0xFF102030), secondary = Color(0xFF405060))
            harness.vm.updatePalette(palette)
            assertEquals(palette, harness.vm.ambientPalette.value)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `remote immersive toggle respects immersive and drawer state`() {
        val harness = Harness(UserSettings(immersiveTimeoutSec = 12))
        try {
            Reflect.invoke(harness.vm, "observeRemoteImmersiveToggle")

            assertTrue(harness.webServerToggle.tryEmit(Unit))
            assertTrue(harness.vm.isImmersive.value)

            assertTrue(harness.webServerToggle.tryEmit(Unit))
            assertFalse(harness.vm.isImmersive.value)
            val timer = Reflect.getField(harness.vm, "immersiveJob") as kotlinx.coroutines.Job
            assertTrue(timer.isActive)

            harness.vm.openDrawer()
            assertFalse(timer.isActive)
            assertTrue(harness.webServerToggle.tryEmit(Unit))
            assertFalse(harness.vm.isImmersive.value)
        } finally {
            harness.close()
        }
    }

    // endregion

    // region sleep timer / favorites / settings

    @Test
    fun `sleep timer cycles state and cancels the previous job`() {
        val harness = Harness()
        try {
            harness.vm.cycleSleepTimer()
            assertEquals(15, harness.vm.sleepTimerMinutes.value)
            val first = Reflect.getField(harness.vm, "sleepJob") as kotlinx.coroutines.Job
            assertTrue(first.isActive)

            harness.vm.cycleSleepTimer()
            assertEquals(30, harness.vm.sleepTimerMinutes.value)
            assertFalse(first.isActive)
            val second = Reflect.getField(harness.vm, "sleepJob") as kotlinx.coroutines.Job
            assertTrue(second.isActive)

            harness.vm.cycleSleepTimer()
            assertEquals(60, harness.vm.sleepTimerMinutes.value)

            harness.vm.cycleSleepTimer()
            assertNull(harness.vm.sleepTimerMinutes.value)
            assertFalse((Reflect.getField(harness.vm, "sleepJob") as kotlinx.coroutines.Job).isActive)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `toggleFavoriteCurrent updates the engine queue and persists the favorite`() {
        val harness = Harness()
        try {
            val favoriteCalls = CopyOnWriteArrayList<Pair<String, Boolean>>()
            Reflect.setField(
                harness.repository,
                "trackDao",
                proxy(TrackDao::class.java) { name, args ->
                    when (name) {
                        "setFavorite" -> {
                            favoriteCalls += args[0] as String to args[1] as Boolean
                            Unit
                        }
                        else -> error("unexpected TrackDao.$name")
                    }
                }
            )
            val audio = track("t1")
            harness.state.value = PlaybackState(currentTrack = audio, queue = listOf(audio), currentIndex = 0)
            Reflect.setField(harness.engineFake.engine, "currentQueue", mutableListOf(audio))

            harness.vm.toggleFavoriteCurrent()
            assertTrue(harness.state.value.currentTrack!!.isFavorite)
            assertTrue(harness.state.value.queue[0].isFavorite)
            assertEquals(listOf("t1" to true), favoriteCalls.toList())

            harness.vm.toggleFavoriteCurrent()
            assertFalse(harness.state.value.currentTrack!!.isFavorite)
            assertEquals(listOf("t1" to true, "t1" to false), favoriteCalls.toList())

            harness.state.value = PlaybackState()
            Reflect.setField(harness.engineFake.engine, "currentQueue", mutableListOf<AudioTrack>())
            harness.vm.toggleFavoriteCurrent()
            assertEquals(2, favoriteCalls.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `preview and lock acoustic preset apply to the engine state`() {
        val harness = Harness()
        try {
            harness.vm.previewAcousticPreset(AcousticPreset.VINYL_WARM)
            assertEquals(AcousticPreset.VINYL_WARM, harness.state.value.acousticPreset)

            harness.vm.lockAcousticPreset(AcousticPreset.BASS_BOOST)
            assertEquals(AcousticPreset.BASS_BOOST, harness.state.value.acousticPreset)
            // The persistence call needs Android DataStore; the scope handler records it.
            assertTrue(harness.testScope.errors.isNotEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `toggleBeatGlow respects performance mode`() {
        val harness = Harness(UserSettings(beatGlowEnabled = true, performanceMode = false))
        try {
            harness.vm.toggleBeatGlow()
            assertFalse(harness.engineFake.beat.enabled)

            harness.settingsFlow.value = UserSettings(beatGlowEnabled = false, performanceMode = false)
            harness.vm.toggleBeatGlow()
            assertTrue(harness.engineFake.beat.enabled)

            harness.settingsFlow.value = UserSettings(beatGlowEnabled = false, performanceMode = true)
            harness.vm.toggleBeatGlow()
            assertFalse(harness.engineFake.beat.enabled)
        } finally {
            harness.close()
        }
    }

    // endregion

    // region lyrics

    @Test
    fun `observeTrackChanges updates palette lyrics and history`() {
        val harness = Harness()
        try {
            val history = CopyOnWriteArrayList<PlaybackHistoryEntity>()
            Reflect.setField(
                harness.repository,
                "historyDao",
                proxy(HistoryDao::class.java) { name, args ->
                    when (name) {
                        "upsertHistory" -> {
                            history += args[0] as PlaybackHistoryEntity
                            Unit
                        }
                        "recordPlayHistory" -> {
                            history += PlaybackHistoryEntity(
                                trackId = args[0] as String,
                                playedAt = args[1] as Long,
                                playCount = 1
                            )
                            Unit
                        }
                        else -> error("unexpected HistoryDao.$name")
                    }
                }
            )
            val manager = Reflect.allocate(LibrarySyncManager::class.java) as LibrarySyncManager
            Reflect.setField(
                manager,
                "trackDao",
                proxy(TrackDao::class.java) { name, _ ->
                    if (name == "getTrackById") null else error("unexpected TrackDao.$name")
                }
            )
            Reflect.setField(harness.repository, "syncManager", manager)
            Reflect.invoke(harness.vm, "observeTrackChanges")

            val audio = track("t1", embeddedLyrics = "[00:01.00]Hello", fallbackColor = 0xFF112233)
            harness.state.value = PlaybackState(currentTrack = audio, queue = listOf(audio), currentIndex = 0)

            val lyricsFlow = Reflect.getField(harness.vm, "_lyrics") as MutableStateFlow<List<LyricLine>>
            awaitUntil { lyricsFlow.value.isNotEmpty() }

            assertEquals(listOf(LyricLine(1_000L, "Hello")), lyricsFlow.value)
            assertEquals(Color(0xFF112233), harness.vm.ambientPalette.value.primary)
            assertEquals(Color(0xFF445566), harness.vm.ambientPalette.value.secondary)
            assertEquals(Color(0xFF778899), harness.vm.ambientPalette.value.accent)
            assertEquals(listOf("t1"), history.map { it.trackId })
        } finally {
            harness.close()
        }
    }

    @Test
    fun `loadLyricsFor falls back to lyricUri when embeddedLyrics is blank`() {
        val harness = Harness()
        try {
            val file = temp.newFile("lyrics.lrc").apply { writeText("[00:02.00]From File") }
            val audio = track("t1", embeddedLyrics = "   ", lyricUri = file.toURI().toString())
            harness.state.value = PlaybackState(currentTrack = audio, queue = listOf(audio), currentIndex = 0)

            Reflect.invoke(harness.vm, "loadLyricsFor", audio)

            val lyricsFlow = Reflect.getField(harness.vm, "_lyrics") as MutableStateFlow<List<LyricLine>>
            awaitUntil { lyricsFlow.value.isNotEmpty() }
            assertEquals(listOf(LyricLine(2_000L, "From File")), lyricsFlow.value)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `loadLyricsFor prefers non blank embedded lyrics over lyricUri`() {
        val harness = Harness()
        try {
            val file = temp.newFile("other.lrc").apply { writeText("[00:09.00]From File") }
            val audio = track(
                "t1",
                embeddedLyrics = "[00:03.00]Embedded",
                lyricUri = file.toURI().toString()
            )
            harness.state.value = PlaybackState(currentTrack = audio, queue = listOf(audio), currentIndex = 0)

            Reflect.invoke(harness.vm, "loadLyricsFor", audio)

            val lyricsFlow = Reflect.getField(harness.vm, "_lyrics") as MutableStateFlow<List<LyricLine>>
            awaitUntil { lyricsFlow.value.isNotEmpty() }
            assertEquals(listOf(LyricLine(3_000L, "Embedded")), lyricsFlow.value)
        } finally {
            harness.close()
        }
    }

    // endregion

    // region playlist message

    @Test
    fun `saveCurrentQueueAsPlaylist ignores empty queues and reports non empty saves`() {
        val harness = Harness()
        try {
            Reflect.setField(harness.repository, "transactionRunner", noopTransactionRunner())
            harness.state.value = PlaybackState()
            harness.vm.saveCurrentQueueAsPlaylist()
            assertNull(harness.vm.queueActionMessage.value)

            val queue = listOf(track("a"), track("b"))
            harness.state.value = PlaybackState(currentTrack = queue[0], queue = queue, currentIndex = 0)
            harness.vm.saveCurrentQueueAsPlaylist()

            val message = harness.vm.queueActionMessage.value
            assertNotNull(message)
            assertTrue(
                "unexpected message: $message",
                Regex("""已保存《客厅歌单 · \d{2}-\d{2} \d{2}:\d{2}》（2 首）""").matches(message!!)
            )
        } finally {
            harness.close()
        }
    }

    // endregion
}
