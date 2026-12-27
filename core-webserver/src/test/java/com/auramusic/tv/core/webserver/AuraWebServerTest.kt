package com.auramusic.tv.core.webserver

import android.media.FakeAudioManager
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.auramusic.tv.core.audio.effects.AcousticEffectController
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.audio.processor.LowFreqBeatProcessor
import com.auramusic.tv.core.data.db.PlaylistDao
import com.auramusic.tv.core.data.db.PlaylistEntity
import com.auramusic.tv.core.data.db.PlaylistTrackCrossRef
import com.auramusic.tv.core.data.db.TrackDao
import com.auramusic.tv.core.data.db.TrackEntity
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.prefs.UserSettings
import com.auramusic.tv.core.data.repository.MusicRepository
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED

/**
 * Tests for [AuraWebServer]. Pure helpers (command parsing, port selection, asset-path
 * sanitization, source form mapping) run directly. The real Ktor CIO server is also started with
 * an Unsafe-allocated server whose preferences/scope are injected, so the auth + ping route,
 * pairing URL and port fallback are exercised over loopback HTTP.
 */
class AuraWebServerTest {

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

    private class ServerHarness(token: String) {
        val server: AuraWebServer = Reflect.allocate(AuraWebServer::class.java) as AuraWebServer

        init {
            val preferences = Reflect.allocate(AppPreferences::class.java) as AppPreferences
            val settingsField = AppPreferences::class.java.getDeclaredField("settingsFlow")
                .apply { isAccessible = true }
            settingsField.set(preferences, MutableStateFlow(UserSettings(pairingToken = token)))

            Reflect.setField(server, "preferences", preferences)
            val ensurer: suspend () -> String = { token }
            Reflect.setField(server, "tokenEnsurer", ensurer)
            Reflect.setField(server, "context", null)
            Reflect.setField(server, "playbackEngine", null)
            Reflect.setField(server, "repository", null)
            Reflect.setField(server, "scope", CoroutineScope(SupervisorJob() + Dispatchers.IO))
            Reflect.setField(server, "json", Json { ignoreUnknownKeys = true; encodeDefaults = true })
            Reflect.setField(server, "lifecycle", null)
            Reflect.setField(server, "server", null)
            Reflect.setField(
                server,
                "wsSessions",
                Collections.synchronizedSet(mutableSetOf<io.ktor.websocket.WebSocketSession>())
            )
            Reflect.setField(server, "activeToken", "")
            val pairing = MutableStateFlow("")
            Reflect.setField(server, "_pairingUrl", pairing)
            Reflect.setField(server, "pairingUrl", pairing.asStateFlow())
            val lanIp = MutableStateFlow("")
            Reflect.setField(server, "_lanIp", lanIp)
            Reflect.setField(server, "lanIp", lanIp.asStateFlow())
            val lanBaseUrl = MutableStateFlow("")
            Reflect.setField(server, "_lanBaseUrl", lanBaseUrl)
            Reflect.setField(server, "lanBaseUrl", lanBaseUrl.asStateFlow())
            val toggle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
            Reflect.setField(server, "_remoteImmersiveToggle", toggle)
            Reflect.setField(server, "remoteImmersiveToggle", toggle.asSharedFlow())
            Reflect.setField(server, "port", AuraWebServer.DEFAULT_PORT)
        }

        fun serverField(): Any? = Reflect.getField(server, "server")
    }

    private data class HttpResult(val status: Int, val body: String)

    /** Minimal HTTP/1.1 GET over a plain socket (java.net.http is not on the Android test bootclasspath). */
    private fun httpGet(url: String, headers: Map<String, String> = emptyMap()): HttpResult {
        val uri = URI(url)
        val port = if (uri.port != -1) uri.port else 80
        Socket().use { socket ->
            socket.soTimeout = 5_000
            socket.connect(InetSocketAddress(uri.host, port), 5_000)
            val path = uri.rawPath.ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
            val request = buildString {
                append("GET ").append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(uri.host).append(':').append(port).append("\r\n")
                append("Connection: close\r\n")
                headers.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
                append("\r\n")
            }
            socket.getOutputStream().apply {
                write(request.toByteArray(Charsets.UTF_8))
                flush()
            }
            val text = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val headerEnd = text.indexOf("\r\n\r\n")
            val head = if (headerEnd >= 0) text.substring(0, headerEnd) else text
            val body = if (headerEnd >= 0) text.substring(headerEnd + 4) else ""
            val status = head.lineSequence().first().split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            return HttpResult(status, body)
        }
    }

    private suspend fun awaitServer(harness: ServerHarness) {
        withTimeoutOrNull(10_000) {
            while (harness.serverField() == null) delay(10)
        }
        assertTrue("server did not start", harness.serverField() != null)
    }

    private fun httpGetRetry(url: String, expectedStatus: Int): HttpResult {
        val deadline = System.currentTimeMillis() + 10_000
        var last: Throwable? = null
        while (System.currentTimeMillis() < deadline) {
            try {
                val response = httpGet(url)
                if (response.status == expectedStatus) return response
                last = AssertionError("unexpected status ${response.status} for $url")
            } catch (t: Throwable) {
                last = t
            }
            Thread.sleep(50)
        }
        throw AssertionError("HTTP endpoint not ready: $url", last)
    }

    private suspend fun stopServer(harness: ServerHarness) {
        val port = harness.server.port
        harness.server.stop()
        withTimeoutOrNull(10_000) {
            while (harness.serverField() != null) delay(10)
        }
        // Wait (best effort) for the listener to be released so the next test can rebind the port.
        withTimeoutOrNull(10_000) {
            while (!canBind(port)) delay(20)
        }
    }

    private fun canBind(port: Int): Boolean = runCatching {
        ServerSocket().use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("0.0.0.0", port), 1)
        }
        true
    }.getOrDefault(false)

    // region pure helpers

    @Test
    fun `parseWsCommand accepts valid frames and ignores malformed ones`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        val full = parseWsCommand(
            json,
            """{"action":"queueMove","fromIndex":1,"toIndex":3,"queueIndex":2,"unknown":true}"""
        )!!
        assertEquals("queueMove", full.action)
        assertEquals(1, full.fromIndex)
        assertEquals(3, full.toIndex)
        assertEquals(2, full.queueIndex)
        assertNull(full.positionMs)

        val minimal = parseWsCommand(json, """{"action":"toggle"}""")!!
        assertEquals("toggle", minimal.action)
        assertNull(minimal.positionMs)
        assertNull(minimal.volumePercent)
        assertNull(minimal.trackId)
        assertNull(minimal.playlistName)

        assertNull(parseWsCommand(json, ""))
        assertNull(parseWsCommand(json, "not json"))
        assertNull(parseWsCommand(json, "null"))
        assertNull(parseWsCommand(json, """{"positionMs":1}"""))
        assertNull(parseWsCommand(json, """{"action":1}"""))
        assertNull(parseWsCommand(json, """{"action":"seek","positionMs":"x"}"""))
        assertNull(parseWsCommand(json, """{"action":"volume","volumePercent":1.5}"""))
    }

    @Test
    fun `selectAvailablePort scans the inclusive fallback window in order`() {
        val attempts = mutableListOf<Int>()
        val port = selectAvailablePort(8765, 4) { candidate ->
            attempts += candidate
            candidate != 8765 && candidate != 8766 && candidate != 8767
        }
        assertEquals(8768, port)
        assertEquals(listOf(8765, 8766, 8767, 8768), attempts)

        assertNull(selectAvailablePort(8765, 4) { false })
        assertEquals(8765, selectAvailablePort(8765, 0) { true })
        assertNull(selectAvailablePort(8765, -1) { true })
    }

    @Test
    fun `sanitizeAssetPath drops traversal segments and keeps dots in file names`() {
        assertEquals("index.html", sanitizeAssetPath("/index.html"))
        assertEquals("assets/app.js", sanitizeAssetPath("assets/app.js"))
        assertEquals("assets/app.js", sanitizeAssetPath("assets//app.js"))
        assertEquals("assets/secret.txt", sanitizeAssetPath("assets/../../secret.txt"))
        assertEquals("etc/passwd", sanitizeAssetPath("../../etc/passwd"))
        assertEquals("index.html", sanitizeAssetPath("./index.html"))
        assertEquals("app..js", sanitizeAssetPath("app..js"))
        assertEquals("assets/app..js", sanitizeAssetPath("assets/app..js"))
        assertEquals("", sanitizeAssetPath("../../"))
        assertEquals("index.html", sanitizeAssetPath("..\\\\..\\\\index.html"))
        assertTrue(!sanitizeAssetPath("assets/../..").contains(".."))
    }

    @Test
    fun `SourceFormRequest toEntity normalizes type host and credentials`() {
        val entity = SourceFormRequest(
            id = "src-1",
            name = "   ",
            type = " smb ",
            host = "  192.168.1.10  ",
            port = 445,
            shareOrRootPath = "  music  ",
            username = "  user  ",
            password = "  p  ",
            domain = " WORKGROUP "
        ).toEntity()

        assertEquals("src-1", entity.id)
        assertEquals("SMB 音源", entity.name)
        assertEquals("SMB", entity.type)
        assertEquals("192.168.1.10", entity.host)
        assertEquals(445, entity.port)
        assertEquals("music", entity.shareOrRootPath)
        assertEquals("user", entity.username)
        assertEquals("  p  ", entity.password)
        assertEquals("WORKGROUP", entity.domain)

        val named = SourceFormRequest(name = "My NAS", type = "webdav", host = "nas.local").toEntity()
        assertEquals("My NAS", named.name)
        assertEquals("WEBDAV", named.type)
        assertNull(named.port)
        assertEquals("", named.shareOrRootPath)
    }

    // endregion

    // region real Ktor server over loopback

    @Test
    fun `start serves authenticated ping and exposes pairing url`() = runBlocking {
        val harness = ServerHarness("tok-123")
        try {
            harness.server.start()
            awaitServer(harness)
            val port = harness.server.port
            assertTrue("unexpected port $port", port in AuraWebServer.DEFAULT_PORT..AuraWebServer.DEFAULT_PORT + 4)
            assertTrue(harness.server.pairingUrl.value.endsWith(":$port/?token=tok-123"))
            assertTrue(harness.server.lanBaseUrl.value.endsWith(":$port"))
            assertTrue(harness.server.lanIp.value.isNotBlank())

            val base = "http://127.0.0.1:$port"
            val ok = httpGetRetry("$base/api/ping?token=tok-123", 200)
            assertTrue(ok.body.contains("LunaGlass Ready"))
            assertEquals(200, httpGet("$base/api/ping", mapOf("X-Aura-Token" to "tok-123")).status)
            assertEquals(401, httpGet("$base/api/ping").status)
            assertEquals(401, httpGet("$base/api/ping?token=wrong").status)
            assertEquals(401, httpGet("$base/api/ping", mapOf("X-Aura-Token" to "wrong")).status)
            assertEquals(404, httpGet("$base/not-an-asset").status)
            assertEquals(404, httpGet("$base/manifest.json").status)
        } finally {
            stopServer(harness)
        }
    }

    @Test
    fun `start falls back to the next free port when the default is busy`() = runBlocking {
        val blocker = ServerSocket()
        try {
            runCatching {
                blocker.reuseAddress = true
                blocker.bind(InetSocketAddress("0.0.0.0", AuraWebServer.DEFAULT_PORT), 1)
            }
            val harness = ServerHarness("tok-fallback")
            try {
                harness.server.start()
                awaitServer(harness)
                val port = harness.server.port
                assertNotEquals(AuraWebServer.DEFAULT_PORT, port)
                assertTrue(port in AuraWebServer.DEFAULT_PORT + 1..AuraWebServer.DEFAULT_PORT + 4)
                assertTrue(harness.server.pairingUrl.value.contains(":$port/?token=tok-fallback"))
                assertEquals(
                    200,
                    httpGetRetry("http://127.0.0.1:$port/api/ping?token=tok-fallback", 200).status
                )
            } finally {
                stopServer(harness)
            }
        } finally {
            runCatching { blocker.close() }
        }
    }

    // endregion

    // region handleWsCommand / resetPairingToken

    private class FakePlayer {
        val mediaIds = mutableListOf<String>()
        var currentIndex = 0
        var currentPosition = 0L
        var duration = 0L
        var isPlaying = false
        var playWhenReady = false
        var volume = 1f
        var pauseAtEnd = false
        var prepareCalls = 0
        var playCalls = 0
        var pauseCalls = 0
        var repeatMode = 0
        var shuffle = false

        val proxy: ExoPlayer = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)
        ) { _, method, args ->
            val a = args ?: emptyArray()
            when (method.name) {
                "setMediaItems" -> {
                    if (a.size == 3) {
                        mediaIds.clear()
                        mediaIds.addAll((a[0] as List<*>).map { (it as MediaItem).mediaId })
                        currentIndex = a[1] as Int
                        currentPosition = a[2] as Long
                    }
                    null
                }
                "addMediaItems" -> {
                    mediaIds.addAll(a[0] as Int, (a[1] as List<*>).map { (it as MediaItem).mediaId })
                    null
                }
                "addMediaItem" -> {
                    if (a.size == 2) mediaIds.add(a[0] as Int, (a[1] as MediaItem).mediaId)
                    null
                }
                "moveMediaItem" -> {
                    move(a[0] as Int, a[1] as Int)
                    null
                }
                "removeMediaItem" -> {
                    remove(a[0] as Int)
                    null
                }
                "clearMediaItems" -> {
                    mediaIds.clear()
                    currentIndex = 0
                    null
                }
                "prepare" -> {
                    prepareCalls++
                    null
                }
                "play" -> {
                    playCalls++
                    isPlaying = true
                    null
                }
                "pause" -> {
                    pauseCalls++
                    isPlaying = false
                    null
                }
                "seekTo" -> {
                    when {
                        a.size == 1 && a[0] is Long -> currentPosition = a[0] as Long
                        a.size == 2 -> {
                            currentIndex = a[0] as Int
                            currentPosition = a[1] as Long
                        }
                    }
                    null
                }
                "seekToNextMediaItem" -> {
                    if (currentIndex < mediaIds.lastIndex) currentIndex++
                    currentPosition = 0L
                    null
                }
                "seekToPreviousMediaItem" -> {
                    if (currentIndex > 0) currentIndex--
                    currentPosition = 0L
                    null
                }
                "hasNextMediaItem" -> currentIndex < mediaIds.lastIndex
                "hasPreviousMediaItem" -> currentIndex > 0
                "getCurrentMediaItemIndex" -> currentIndex
                "getCurrentPosition" -> currentPosition
                "getDuration" -> duration
                "isPlaying" -> isPlaying
                "getPlayerError" -> null
                "getRepeatMode" -> repeatMode
                "isShuffleModeEnabled" -> shuffle
                "getPauseAtEndOfMediaItems" -> pauseAtEnd
                "getVolume" -> volume
                "getPlayWhenReady" -> playWhenReady
                "setPlayWhenReady" -> {
                    playWhenReady = a[0] as Boolean
                    null
                }
                "setRepeatMode" -> {
                    repeatMode = a[0] as Int
                    null
                }
                "setShuffleModeEnabled" -> {
                    shuffle = a[0] as Boolean
                    null
                }
                "setPauseAtEndOfMediaItems" -> {
                    pauseAtEnd = a[0] as Boolean
                    null
                }
                "setVolume" -> {
                    volume = a[0] as Float
                    null
                }
                "release", "addListener", "removeListener" -> null
                "toString" -> "FakeExoPlayer"
                "hashCode" -> 0
                "equals" -> false
                else -> null
            }
        } as ExoPlayer

        private fun move(from: Int, to: Int) {
            val item = mediaIds.removeAt(from)
            mediaIds.add(to, item)
            when {
                currentIndex == from -> currentIndex = to
                from < currentIndex && to >= currentIndex -> currentIndex--
                from > currentIndex && to <= currentIndex -> currentIndex++
            }
        }

        private fun remove(index: Int) {
            mediaIds.removeAt(index)
            when {
                mediaIds.isEmpty() -> currentIndex = 0
                index < currentIndex -> currentIndex--
                currentIndex >= mediaIds.size -> currentIndex = mediaIds.size - 1
            }
        }
    }

    private class WsEngine {
        val player = FakePlayer()
        val state = MutableStateFlow(PlaybackState())
        val audio = FakeAudioManager()
        val engine: AuraPlaybackEngine = Reflect.allocate(AuraPlaybackEngine::class.java) as AuraPlaybackEngine

        init {
            Reflect.setField(engine, "scope", CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
            Reflect.setField(engine, "beatProcessor", LowFreqBeatProcessor())
            Reflect.setField(engine, "effectController", AcousticEffectController())
            Reflect.setField(engine, "_playbackState", state)
            Reflect.setField(engine, "playbackState", state.asStateFlow())
            Reflect.setField(engine, "currentQueue", mutableListOf<AudioTrack>())
            Reflect.setField(engine, "replayGainEnabled", true)
            Reflect.setField(engine, "gaplessEnabled", true)
            Reflect.setField(engine, "consecutiveErrors", 0)
            Reflect.setField(engine, "exoPlayer\$delegate", lazyOf(player.proxy))
            Reflect.setField(engine, "mediaItemFactory", { track: AudioTrack ->
                MediaItem.Builder().setMediaId(track.id).build()
            })
            Reflect.setField(engine, "audioManager", audio)
        }
    }

    private class FakeWsSession(private val failOnSend: Boolean = false) {
        val closes = CopyOnWriteArrayList<CloseReason>()
        var sendAttempts = 0
        val proxy: WebSocketSession = Proxy.newProxyInstance(
            WebSocketSession::class.java.classLoader, arrayOf(WebSocketSession::class.java)
        ) { _, method, args ->
            val a = args ?: emptyArray()
            when (method.name) {
                "send" -> {
                    sendAttempts++
                    if (failOnSend) throw IllegalStateException("close failed")
                    val frame = a[0] as Frame
                    if (frame is Frame.Close) closes += frame.readReason()
                    Unit
                }
                "flush", "terminate" -> Unit
                "toString" -> "FakeWsSession"
                "hashCode" -> 0
                "equals" -> false
                else -> null
            }
        } as WebSocketSession
    }

    private inner class WsHarness {
        val wsEngine = WsEngine()
        val repository: MusicRepository = Reflect.allocate(MusicRepository::class.java) as MusicRepository
        val server: AuraWebServer = Reflect.allocate(AuraWebServer::class.java) as AuraWebServer
        val toggle = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 4)
        val allTracks = MutableStateFlow<List<AudioTrack>>(emptyList())
        val playlists = CopyOnWriteArrayList<PlaylistEntity>()
        val refs = CopyOnWriteArrayList<PlaylistTrackCrossRef>()
        val dbTracks = ConcurrentHashMap<String, TrackEntity>()
        val wsSessions: MutableSet<WebSocketSession> =
            Collections.synchronizedSet(mutableSetOf<WebSocketSession>())
        val pairing = MutableStateFlow("")
        val lanIp = MutableStateFlow("")
        val lanBaseUrl = MutableStateFlow("")

        init {
            Reflect.setField(repository, "allPlayableTracksFlow", allTracks.asStateFlow())
            Reflect.setField(
                repository,
                "trackDao",
                proxy(TrackDao::class.java) { name, args ->
                    when (name) {
                        "observeVisibleTracks" -> MutableStateFlow(dbTracks.values.filterNot { it.isOfflineHidden })
                        "getTrackById" -> dbTracks[args[0] as String]
                        else -> error("unexpected TrackDao.$name")
                    }
                }
            )
            Reflect.setField(
                repository,
                "playlistDao",
                proxy(PlaylistDao::class.java) { name, args ->
                    when (name) {
                        "upsertPlaylist" -> {
                            playlists += args[0] as PlaylistEntity
                            Unit
                        }
                        "insertRefs" -> {
                            refs += (args[0] as List<*>).map { it as PlaylistTrackCrossRef }
                            Unit
                        }
                        else -> error("unexpected PlaylistDao.$name")
                    }
                }
            )
            Reflect.setField(repository, "transactionRunner", executingTransactionRunner())

            Reflect.setField(server, "json", Json { ignoreUnknownKeys = true; encodeDefaults = true })
            Reflect.setField(server, "mainDispatcher", Dispatchers.Unconfined)
            Reflect.setField(server, "playbackEngine", wsEngine.engine)
            Reflect.setField(server, "repository", repository)
            Reflect.setField(server, "_remoteImmersiveToggle", toggle)
            Reflect.setField(server, "remoteImmersiveToggle", toggle.asSharedFlow())
            Reflect.setField(server, "_pairingUrl", pairing)
            Reflect.setField(server, "pairingUrl", pairing.asStateFlow())
            Reflect.setField(server, "_lanIp", lanIp)
            Reflect.setField(server, "lanIp", lanIp.asStateFlow())
            Reflect.setField(server, "_lanBaseUrl", lanBaseUrl)
            Reflect.setField(server, "lanBaseUrl", lanBaseUrl.asStateFlow())
            Reflect.setField(server, "wsSessions", wsSessions)
            Reflect.setField(server, "port", 8765)
            Reflect.setField(server, "activeToken", "old-token")
            val regenerator: suspend () -> String = { "new-token" }
            Reflect.setField(server, "tokenRegenerator", regenerator)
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

    private fun audioTrack(id: String, durationMs: Long = 10_000L) = AudioTrack(
        id = id,
        sourceId = "src-1",
        sourceType = SourceType.LOCAL,
        filePath = "folder/$id.flac",
        streamUri = "file:///$id",
        title = "Title $id",
        artist = "Artist",
        album = "Album",
        durationMs = durationMs
    )

    private fun dbTrack(id: String) = TrackEntity(
        id = id,
        sourceId = "src-1",
        sourceType = "LOCAL",
        filePath = "folder/$id.flac",
        parentFolder = "folder",
        streamUri = "file:///$id",
        title = "Title $id",
        artist = "Artist",
        album = "Album",
        durationMs = 10_000L
    )

    @Test
    fun `handleWsCommand dispatches transport volume and immersive commands`() = runBlocking {
        val h = WsHarness()
        val t0 = audioTrack("t0", durationMs = 10_000)
        val t1 = audioTrack("t1", durationMs = 20_000)
        h.wsEngine.engine.setQueueAndPlay(listOf(t0, t1), 0)

        h.server.handleWsCommand("""{"action":"toggle"}""")
        assertTrue(h.wsEngine.player.isPlaying)
        assertEquals(1, h.wsEngine.player.playCalls)

        h.server.handleWsCommand("""{"action":"toggle"}""")
        assertFalse(h.wsEngine.player.isPlaying)
        assertEquals(1, h.wsEngine.player.pauseCalls)

        h.server.handleWsCommand("""{"action":"next"}""")
        assertEquals(1, h.wsEngine.player.currentIndex)
        h.wsEngine.player.currentPosition = 0
        h.server.handleWsCommand("""{"action":"prev"}""")
        assertEquals(0, h.wsEngine.player.currentIndex)

        h.server.handleWsCommand("""{"action":"seek","positionMs":5000}""")
        assertEquals(5_000L, h.wsEngine.player.currentPosition)
        assertEquals(5_000L, h.wsEngine.state.value.positionMs)

        h.server.handleWsCommand("""{"action":"volume","volumePercent":150}""")
        assertEquals(100, h.wsEngine.state.value.volumePercent)
        assertEquals(15, h.wsEngine.audio.setCalls.last().second)

        h.server.handleWsCommand("""{"action":"immersive"}""")
        assertEquals(1, h.toggle.replayCache.size)
    }

    @Test
    fun `handleWsCommand dispatches queue and playlist commands`() = runBlocking {
        val h = WsHarness()
        val t0 = audioTrack("t0")
        val t1 = audioTrack("t1")
        val t2 = audioTrack("t2")
        h.allTracks.value = listOf(t0, t1, t2)
        h.dbTracks["tX"] = dbTrack("tX")

        h.server.handleWsCommand("""{"action":"playTrack","trackId":"t1"}""")
        assertEquals(listOf("t0", "t1", "t2"), h.wsEngine.state.value.queue.map { it.id })
        assertEquals(1, h.wsEngine.state.value.currentIndex)

        h.server.handleWsCommand("""{"action":"enqueueNext","trackId":"tX"}""")
        assertEquals(listOf("t0", "t1", "tX", "t2"), h.wsEngine.state.value.queue.map { it.id })

        h.server.handleWsCommand("""{"action":"queueMove","fromIndex":2,"toIndex":0}""")
        assertEquals(listOf("tX", "t0", "t1", "t2"), h.wsEngine.state.value.queue.map { it.id })
        assertEquals(2, h.wsEngine.state.value.currentIndex)

        h.server.handleWsCommand("""{"action":"queueRemove","queueIndex":0}""")
        assertEquals(listOf("t0", "t1", "t2"), h.wsEngine.state.value.queue.map { it.id })
        assertEquals(1, h.wsEngine.state.value.currentIndex)
        assertEquals("t1", h.wsEngine.state.value.currentTrack?.id)

        h.server.handleWsCommand("""{"action":"queueSkip","queueIndex":2}""")
        assertEquals(2, h.wsEngine.player.currentIndex)
        assertTrue(h.wsEngine.player.isPlaying)

        h.server.handleWsCommand("""{"action":"savePlaylist","playlistName":"   "}""")
        assertEquals(1, h.playlists.size)
        assertEquals("手机遥控歌单", h.playlists.single().name)
        assertEquals(listOf("t0", "t1", "t2"), h.refs.sortedBy { it.sortOrder }.map { it.trackId })

        h.server.handleWsCommand("""{"action":"savePlaylist","playlistName":"  Road Trip  "}""")
        assertEquals(2, h.playlists.size)
        assertEquals("Road Trip", h.playlists.last().name)
    }

    @Test
    fun `savePlaylist ignores an empty queue even with a valid name`() = runBlocking {
        val h = WsHarness()
        assertTrue(h.wsEngine.state.value.queue.isEmpty())

        h.server.handleWsCommand("""{"action":"savePlaylist","playlistName":"Road Trip"}""")

        assertTrue(h.playlists.isEmpty())
        assertTrue(h.refs.isEmpty())
    }

    @Test
    fun `handleWsCommand ignores invalid frames unknown actions and missing or out of range parameters`() = runBlocking {
        val h = WsHarness()
        val before = h.wsEngine.state.value
        val frames = listOf(
            "", "not json", "{}", """{"action":42}""", """{"action":"seek","positionMs":"x"}""",
            """{"action":"unknown"}""", """{"action":"seek"}""", """{"action":"volume"}""",
            """{"action":"queueMove","fromIndex":0}""", """{"action":"queueMove","toIndex":1}""",
            """{"action":"queueRemove"}""", """{"action":"queueSkip"}""",
            """{"action":"enqueueNext"}""", """{"action":"playTrack"}""",
            """{"action":"playTrack","trackId":"missing"}""",
            """{"action":"enqueueNext","trackId":"missing"}""",
            """{"action":"queueRemove","queueIndex":99}""",
            """{"action":"queueSkip","queueIndex":-1}""",
            """{"action":"queueMove","fromIndex":99,"toIndex":0}"""
        )

        frames.forEach { h.server.handleWsCommand(it) }

        assertEquals(before, h.wsEngine.state.value)
        assertEquals(0, h.wsEngine.player.playCalls)
        assertEquals(0, h.wsEngine.player.pauseCalls)
        assertEquals(0, h.wsEngine.player.prepareCalls)
        assertTrue(h.toggle.replayCache.isEmpty())
        assertTrue(h.playlists.isEmpty())
        assertTrue(h.refs.isEmpty())
    }

    @Test
    fun `resetPairingToken rotates the token refreshes the url and closes every session`() = runBlocking {
        val h = WsHarness()
        val ok = FakeWsSession()
        val failing = FakeWsSession(failOnSend = true)
        h.wsSessions += ok.proxy
        h.wsSessions += failing.proxy

        val url = h.server.resetPairingToken()

        assertEquals("new-token", Reflect.getField(h.server, "activeToken"))
        assertEquals("http://" + h.lanIp.value + ":8765/?token=new-token", url)
        assertEquals(url, h.pairing.value)
        assertEquals(url.removeSuffix("/?token=new-token"), h.lanBaseUrl.value)
        assertEquals(1, ok.closes.size)
        assertEquals(CloseReason.Codes.VIOLATED_POLICY, ok.closes.single().knownReason)
        assertEquals("Pairing token reset", ok.closes.single().message)
        assertEquals(1, failing.sendAttempts)
    }

    // endregion


    @Test fun browseRequiresAuthAndFiltersVisibleTracks() = runBlocking {
        val harness = ServerHarness("browse")
        val data = WsHarness()
        data.dbTracks["a"] = dbTrack("a").copy(parentFolder = "A & B")
        data.dbTracks["b"] = dbTrack("b").copy(sourceId = "src-2", artist = "Other")
        data.dbTracks["c"] = dbTrack("c").copy(isOfflineHidden = true)
        Reflect.setField(harness.server, "repository", data.repository)
        try {
            harness.server.start()
            awaitServer(harness)
            val base = "http://127.0.0.1:${harness.server.port}/api/library"
            httpGetRetry("$base/albums?token=browse", 200)
            for (kind in listOf("albums", "artists", "folders", "tracks")) {
                assertEquals(401, httpGet("$base/$kind").status)
                assertEquals(401, httpGet("$base/$kind?token=wrong").status)
                val result = httpGet("$base/$kind?sourceId=src-1", mapOf("X-Aura-Token" to "browse"))
                assertEquals(200, result.status)
                assertFalse(result.body.contains("src-2"))
                assertFalse(result.body.contains("Title c"))
                assertFalse(result.body.contains("streamUri"))
                if (kind != "tracks") assertTrue(result.body.contains("\"count\":1"))
            }
            val filtered = httpGet("$base/tracks?token=browse&album=Album&artist=Artist&folder=A%20%26%20B").body
            assertTrue(filtered.contains("Title a"))
            assertFalse(filtered.contains("Title b"))
            for (filter in listOf("album", "artist", "folder", "sourceId")) {
                assertTrue(httpGet("$base/tracks?token=browse&$filter=missing").body.contains("[]"))
            }
        } finally {
            stopServer(harness)
        }
    }


    @Test fun bulkPlaybackAndInsertionPreserveRequestedOrder() = runBlocking {
        val h = WsHarness()
        h.allTracks.value = listOf("a", "b", "c", "d").map { audioTrack(it) }
        h.server.handleWsCommand("""{"action":"playTracks","trackIds":["d","missing","a"]}""")
        assertEquals(listOf("d","a"), h.wsEngine.player.mediaIds)
        h.server.handleWsCommand("""{"action":"enqueueTracks","trackIds":["c","b"]}""")
        assertEquals(listOf("d","c","b","a"), h.wsEngine.player.mediaIds)
    }

}
