package com.auramusic.tv.feature.settings

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import com.auramusic.tv.core.audio.effects.AcousticEffectController
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.audio.processor.LowFreqBeatProcessor
import com.auramusic.tv.core.data.cache.CoverCacheManager
import com.auramusic.tv.core.data.db.SourceDao
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.db.TrackDao
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.prefs.UserSettings
import com.auramusic.tv.core.data.repository.MusicRepository
import com.auramusic.tv.core.data.scanner.LibrarySyncManager
import com.auramusic.tv.core.data.telemetry.TelemetryTracker
import com.auramusic.tv.core.data.update.AppUpdateManager
import com.auramusic.tv.core.data.update.UpdateManifest
import com.auramusic.tv.core.data.update.UpdateUiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED

/**
 * JVM tests for [SettingsViewModel] state logic: source-add validation/success/failure, playback
 * toggles, cache size, scan triggers, source deletion and update prompt dismissal. The ViewModel
 * and its dependencies are Unsafe-allocated with only the fields each scenario needs; DataStore
 * preference writes fail inside the injected scope's exception handler.
 */
class SettingsViewModelTest {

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
    }

    private class TestScope {
        val errors = CopyOnWriteArrayList<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error -> errors += error }
        )
    }

    /** A dispatcher that accepts coroutines but never runs them. */
    private val dropDispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    }

    private class EngineFake {
        val state = MutableStateFlow(PlaybackState())
        val beat = LowFreqBeatProcessor()
        val engine: AuraPlaybackEngine = Reflect.allocate(AuraPlaybackEngine::class.java) as AuraPlaybackEngine
        val pauseAtEndCalls = CopyOnWriteArrayList<Boolean>()
        val volumeCalls = CopyOnWriteArrayList<Float>()

        init {
            val player = Proxy.newProxyInstance(
                ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "setPauseAtEndOfMediaItems" -> {
                        pauseAtEndCalls += args[0] as Boolean
                        null
                    }
                    "setVolume" -> {
                        volumeCalls += args[0] as Float
                        null
                    }
                    "getPlayerError" -> null
                    "setMediaItems", "prepare", "setPlayWhenReady", "play", "pause", "release" -> null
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

    private class Harness(settings: UserSettings = UserSettings()) {
        val testScope = TestScope()
        val engineFake = EngineFake()
        val settingsFlow = MutableStateFlow(settings)
        val repository: MusicRepository = Reflect.allocate(MusicRepository::class.java) as MusicRepository
        val vm: SettingsViewModel = Reflect.allocate(SettingsViewModel::class.java) as SettingsViewModel
        val manualStatus = MutableStateFlow<String?>(null)
        val testing = MutableStateFlow(false)
        val cacheSize = MutableStateFlow(0f)

        init {
            Reflect.setField(vm, "testScope", testScope.scope)
            Reflect.setField(vm, "repository", repository)
            Reflect.setField(vm, "playbackEngine", engineFake.engine)
            Reflect.setField(vm, "settings", settingsFlow.asStateFlow())
            setFlow("_manualAddStatus", "manualAddStatus", manualStatus)
            setFlow("_isTestingSource", "isTestingSource", testing)
            setFlow("_cacheSizeMb", "cacheSizeMb", cacheSize)
            Reflect.setField(vm, "sources", MutableStateFlow(emptyList<SourceEntity>()).asStateFlow())
            Reflect.setField(vm, "scanProgress", MutableStateFlow(com.auramusic.tv.core.data.scanner.ScanProgress()).asStateFlow())
            Reflect.setField(vm, "pairingUrl", MutableStateFlow("").asStateFlow())
            Reflect.setField(vm, "lanIp", MutableStateFlow("").asStateFlow())
            Reflect.setField(vm, "lanBaseUrl", MutableStateFlow("").asStateFlow())
            Reflect.setField(vm, "sourceAddedEvents", MutableSharedFlow<SourceEntity>())
            Reflect.setField(vm, "updateState", MutableStateFlow<UpdateUiState>(UpdateUiState.Idle).asStateFlow())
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

    private fun fakeTelemetry(): TelemetryTracker {
        val telemetry = Reflect.allocate(TelemetryTracker::class.java) as TelemetryTracker
        Reflect.setField(telemetry, "endpointUrl", "")
        return telemetry
    }

    private fun fakePreferences(settings: UserSettings = UserSettings()): AppPreferences {
        val prefs = Reflect.allocate(AppPreferences::class.java) as AppPreferences
        Reflect.setField(prefs, "settingsFlow", MutableStateFlow(settings))
        return prefs
    }

    private fun awaitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue("condition was not met within ${timeoutMs}ms", condition())
    }

    // region addManualSource

    @Test
    fun `addManualSource rejects a blank host without starting a test`() {
        val harness = Harness()
        try {
            var success = 0
            harness.vm.addManualSource(SourceType.LOCAL, "My NAS", "   ", "", "", "") { success++ }

            assertEquals(0, success)
            assertFalse(harness.vm.isTestingSource.value)
            assertEquals(
                "请先填写服务器地址（如 192.168.5.145:14533）",
                harness.vm.manualAddStatus.value
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun `addManualSource ignores a concurrent call while testing`() {
        val harness = Harness()
        try {
            harness.testing.value = true
            var success = 0
            harness.vm.addManualSource(SourceType.LOCAL, "My NAS", "", "", "", "") { success++ }

            assertEquals(0, success)
            assertNull(harness.vm.manualAddStatus.value)
            assertTrue(harness.vm.isTestingSource.value)
        } finally {
            harness.close()
        }
    }

    private fun installSourceRepository(
        harness: Harness,
        onUpsert: (SourceEntity) -> Unit = {}
    ): Pair<LibrarySyncManager, MutableSet<SourceEntity>> {
        val manager = Reflect.allocate(LibrarySyncManager::class.java) as LibrarySyncManager
        val scanning = ConcurrentHashMap.newKeySet<SourceEntity>()
        Reflect.setField(manager, "scanning", scanning)
        Reflect.setField(manager, "scope", CoroutineScope(SupervisorJob() + dropDispatcher))
        Reflect.setField(harness.repository, "syncManager", manager)
        Reflect.setField(
            harness.repository,
            "sourceDao",
            proxy(SourceDao::class.java) { name, args ->
                when (name) {
                    "upsert" -> {
                        onUpsert(args[0] as SourceEntity)
                        Unit
                    }
                    else -> error("unexpected SourceDao.$name")
                }
            }
        )
        Reflect.setField(
            harness.repository,
            "_sourceAddedEvents",
            MutableSharedFlow<SourceEntity>(extraBufferCapacity = 4)
        )
        Reflect.setField(harness.vm, "telemetry", fakeTelemetry())
        return manager to scanning
    }

    @Test
    fun `addManualSource success persists a normalized local source and reports success`() {
        val harness = Harness()
        try {
            val dir = temp.newFolder("music")
            val upserts = CopyOnWriteArrayList<SourceEntity>()
            val (manager, scanning) = installSourceRepository(harness) { upserts += it }
            var success = 0

            harness.vm.addManualSource(
                SourceType.LOCAL, "My NAS", "  ${dir.absolutePath}  ", "  ", "  user  ", "  pw  "
            ) { success++ }

            assertEquals(1, success)
            assertFalse(harness.vm.isTestingSource.value)
            assertEquals("连接成功，已开始扫描曲库", harness.vm.manualAddStatus.value)
            val saved = upserts.single()
            assertTrue(saved.id.startsWith("src_"))
            assertEquals("LOCAL", saved.type)
            assertEquals("My NAS", saved.name)
            assertEquals(dir.absolutePath, saved.host)
            assertEquals("user", saved.username)
            assertEquals("  pw  ", saved.password)
            assertTrue(scanning.contains(saved))
            assertNotNull(Reflect.getField(manager, "scanning"))
        } finally {
            harness.close()
        }
    }

    @Test
    fun `addManualSource failure reports the connection error and does not persist`() {
        val harness = Harness()
        try {
            val upserts = CopyOnWriteArrayList<SourceEntity>()
            installSourceRepository(harness) { upserts += it }
            var success = 0
            val missing = File(temp.root, "does-not-exist").absolutePath

            harness.vm.addManualSource(SourceType.LOCAL, "My NAS", missing, "", "", "") { success++ }

            assertEquals(0, success)
            assertFalse(harness.vm.isTestingSource.value)
            assertEquals("连接失败：目录不存在", harness.vm.manualAddStatus.value)
            assertTrue(upserts.isEmpty())
        } finally {
            harness.close()
        }
    }

    // endregion

    // region toggles

    @Test
    fun `toggleReplayGain and toggleGapless mirror the new value to the engine`() {
        val harness = Harness(UserSettings(replayGainEnabled = true, gaplessEnabled = true))
        try {
            Reflect.setField(harness.vm, "preferences", fakePreferences())

            harness.vm.toggleReplayGain()
            assertEquals(false, Reflect.getField(harness.engineFake.engine, "replayGainEnabled"))
            harness.settingsFlow.value = UserSettings(replayGainEnabled = false, gaplessEnabled = true)
            harness.vm.toggleReplayGain()
            assertEquals(true, Reflect.getField(harness.engineFake.engine, "replayGainEnabled"))

            harness.vm.toggleGapless()
            assertEquals(false, Reflect.getField(harness.engineFake.engine, "gaplessEnabled"))
            assertEquals(listOf(true), harness.engineFake.pauseAtEndCalls)
            harness.settingsFlow.value = UserSettings(replayGainEnabled = true, gaplessEnabled = false)
            harness.vm.toggleGapless()
            assertEquals(true, Reflect.getField(harness.engineFake.engine, "gaplessEnabled"))
            assertEquals(listOf(true, false), harness.engineFake.pauseAtEndCalls)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `togglePerformanceMode disables beat glow while active and restores it`() {
        val harness = Harness(UserSettings(performanceMode = false, beatGlowEnabled = true))
        try {
            harness.vm.togglePerformanceMode()
            assertFalse(harness.engineFake.beat.enabled)

            harness.settingsFlow.value = UserSettings(performanceMode = true, beatGlowEnabled = true)
            harness.vm.togglePerformanceMode()
            assertTrue(harness.engineFake.beat.enabled)

            harness.settingsFlow.value = UserSettings(performanceMode = true, beatGlowEnabled = false)
            harness.vm.togglePerformanceMode()
            assertFalse(harness.engineFake.beat.enabled)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `toggleBeatGlow respects performance mode`() {
        val harness = Harness(UserSettings(performanceMode = false, beatGlowEnabled = false))
        try {
            harness.vm.toggleBeatGlow()
            assertTrue(harness.engineFake.beat.enabled)

            harness.settingsFlow.value = UserSettings(performanceMode = true, beatGlowEnabled = false)
            harness.vm.toggleBeatGlow()
            assertFalse(harness.engineFake.beat.enabled)

            harness.settingsFlow.value = UserSettings(performanceMode = true, beatGlowEnabled = true)
            harness.vm.toggleBeatGlow()
            assertFalse(harness.engineFake.beat.enabled)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `immersive timeout cycles 12 15 30`() {
        assertEquals(15, nextImmersiveTimeoutSec(12))
        assertEquals(30, nextImmersiveTimeoutSec(15))
        assertEquals(12, nextImmersiveTimeoutSec(30))
        assertEquals(12, nextImmersiveTimeoutSec(0))
        assertEquals(12, nextImmersiveTimeoutSec(99))
    }

    @Test
    fun `preview and lock acoustic preset apply to the engine state`() {
        val harness = Harness()
        try {
            Reflect.setField(harness.vm, "preferences", fakePreferences())
            harness.vm.previewAcousticPreset(com.auramusic.tv.core.audio.model.AcousticPreset.VINYL_WARM)
            assertEquals(
                com.auramusic.tv.core.audio.model.AcousticPreset.VINYL_WARM,
                harness.engineFake.state.value.acousticPreset
            )
            harness.vm.lockAcousticPreset(com.auramusic.tv.core.audio.model.AcousticPreset.BASS_BOOST)
            assertEquals(
                com.auramusic.tv.core.audio.model.AcousticPreset.BASS_BOOST,
                harness.engineFake.state.value.acousticPreset
            )
        } finally {
            harness.close()
        }
    }

    // endregion

    // region cache / sources / update prompt

    @Test
    fun `refreshCacheSize and clearCoverCache reflect the cache directory`() {
        val harness = Harness()
        try {
            val cacheRoot = temp.newFolder("aura_cover_cache")
            File(cacheRoot, "cover.bin").writeBytes(ByteArray(1_048_576))
            val cacheManager = Reflect.allocate(CoverCacheManager::class.java) as CoverCacheManager
            Reflect.setField(cacheManager, "cacheRoot", cacheRoot)
            Reflect.setField(harness.vm, "coverCacheManager", cacheManager)

            harness.vm.refreshCacheSize()
            awaitUntil { harness.vm.cacheSizeMb.value > 0f }
            assertEquals(1.0f, harness.vm.cacheSizeMb.value, 0.001f)

            harness.vm.clearCoverCache()
            awaitUntil { harness.vm.cacheSizeMb.value == 0f && cacheRoot.exists() }
            assertEquals(0f, harness.vm.cacheSizeMb.value, 0f)
            assertFalse(File(cacheRoot, "cover.bin").exists())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `rescanSource delegates to the sync manager`() {
        val harness = Harness()
        try {
            val manager = Reflect.allocate(LibrarySyncManager::class.java) as LibrarySyncManager
            val scanning = ConcurrentHashMap.newKeySet<SourceEntity>()
            Reflect.setField(manager, "scanning", scanning)
            Reflect.setField(manager, "scope", CoroutineScope(SupervisorJob() + dropDispatcher))
            Reflect.setField(harness.repository, "syncManager", manager)
            val source = SourceEntity(id = "s1", name = "NAS", type = "SUBSONIC", host = "http://nas")

            harness.vm.rescanSource(source)

            assertTrue(scanning.contains(source))
        } finally {
            harness.close()
        }
    }

    @Test
    fun `deleteSource deletes tracks then the source inside a transaction`() {
        val harness = Harness()
        try {
            val operations = CopyOnWriteArrayList<String>()
            Reflect.setField(
                harness.repository,
                "trackDao",
                proxy(TrackDao::class.java) { name, _ ->
                    when (name) {
                        "deleteBySource" -> {
                            operations += "deleteTracks"
                            Unit
                        }
                        else -> error("unexpected TrackDao.$name")
                    }
                }
            )
            Reflect.setField(
                harness.repository,
                "sourceDao",
                proxy(SourceDao::class.java) { name, _ ->
                    when (name) {
                        "deleteById" -> {
                            operations += "deleteSource"
                            Unit
                        }
                        else -> error("unexpected SourceDao.$name")
                    }
                }
            )
            Reflect.setField(harness.repository, "transactionRunner", executingTransactionRunner())

            harness.vm.deleteSource("s1")

            assertEquals(listOf("deleteTracks", "deleteSource"), operations.toList())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `dismissUpdatePrompt preserves mandatory updates and clears optional prompts`() {
        val harness = Harness()
        try {
            val manager = Reflect.allocate(AppUpdateManager::class.java) as AppUpdateManager
            val state = MutableStateFlow<UpdateUiState>(
                UpdateUiState.Available(UpdateManifest(versionCode = 2, versionName = "1.0.2"))
            )
            Reflect.setField(manager, "_state", state)
            Reflect.setField(manager, "state", state.asStateFlow())
            Reflect.setField(harness.vm, "updateManager", manager)

            harness.vm.dismissUpdatePrompt()
            assertEquals(UpdateUiState.Idle, state.value)

            val forced = UpdateUiState.Available(UpdateManifest(versionCode = 2, versionName = "2"), isForced = true)
            state.value = forced
            harness.vm.dismissUpdatePrompt()
            assertEquals(forced, state.value)

            state.value = UpdateUiState.Error("boom")
            harness.vm.dismissUpdatePrompt()
            assertEquals(UpdateUiState.Idle, state.value)

            state.value = UpdateUiState.Checking
            harness.vm.dismissUpdatePrompt()
            assertEquals(UpdateUiState.Checking, state.value)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `clearManualAddStatus clears the message`() {
        val harness = Harness()
        try {
            harness.manualStatus.value = "failed"
            harness.vm.clearManualAddStatus()
            assertNull(harness.vm.manualAddStatus.value)
        } finally {
            harness.close()
        }
    }

    // endregion
}
