package com.auramusic.tv.core.webserver

import android.content.Context
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.repository.MusicRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

@UnstableApi
@Singleton
class AuraWebServer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playbackEngine: AuraPlaybackEngine,
    private val repository: MusicRepository,
    private val preferences: AppPreferences
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "Web server coroutine recovered from: ${throwable.message}", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Test seam: local JVM tests replace the Main dispatcher used to apply remote commands. */
    internal var mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate

    /** Test seams for pairing-token persistence (backed by DataStore in production). */
    internal var tokenEnsurer: suspend () -> String = { preferences.ensurePairingToken() }
    internal var tokenRegenerator: suspend () -> String = { preferences.regeneratePairingToken() }

    private var lifecycle: Job? = null
    private var server: EmbeddedServer<*, *>? = null
    private val wsSessions = Collections.synchronizedSet(mutableSetOf<WebSocketSession>())

    @Volatile
    private var activeToken: String = ""

    private val _pairingUrl = MutableStateFlow("")
    val pairingUrl: StateFlow<String> = _pairingUrl.asStateFlow()

    private val _lanIp = MutableStateFlow("")
    val lanIp: StateFlow<String> = _lanIp.asStateFlow()

    private val _lanBaseUrl = MutableStateFlow("")
    val lanBaseUrl: StateFlow<String> = _lanBaseUrl.asStateFlow()

    private val _remoteImmersiveToggle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val remoteImmersiveToggle: SharedFlow<Unit> = _remoteImmersiveToggle.asSharedFlow()

    /** Actual listening port (may fall back to 8766+ when the default port is already bound). */
    @Volatile
    var port: Int = DEFAULT_PORT
        private set

    // Preserve Activity start/stop ordering without blocking the main thread on CIO shutdown.
    @Synchronized
    private fun scheduleLifecycle(action: suspend () -> Unit) {
        val previous = lifecycle
        lifecycle = scope.launch {
            previous?.join()
            action()
        }
    }

    fun start() = scheduleLifecycle {
        if (server == null) {
            activeToken = tokenEnsurer()
            startKtorEngine()
        }
    }

    suspend fun resetPairingToken(): String {
        activeToken = tokenRegenerator()
        refreshPairingUrl()
        // Close existing WebSocket sessions so revoked clients must re-scan
        val snapshot = synchronized(wsSessions) { wsSessions.toList() }
        snapshot.forEach { session ->
            try {
                session.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Pairing token reset"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Ignore per-session close failures so remaining sessions still close.
            }
        }
        return _pairingUrl.value
    }

    fun refreshPairingUrl() {
        val ip = NetworkUtils.getLocalIpAddress()
        _lanIp.value = ip
        _lanBaseUrl.value = "http://$ip:$port"
        _pairingUrl.value = "http://$ip:$port/?token=$activeToken"
    }

    private fun startKtorEngine() {
        val selectedPort = selectAvailablePort(DEFAULT_PORT, PORT_FALLBACK_RANGE, ::isPortAvailable)
        if (selectedPort == null) {
            Log.w(TAG, "No free port in ${DEFAULT_PORT}..${DEFAULT_PORT + PORT_FALLBACK_RANGE}; phone remote stays offline")
            return
        }
        port = selectedPort
        refreshPairingUrl()
        try {
            server = embeddedServer(CIO, port = port, host = "0.0.0.0") {
                install(ContentNegotiation) { json(json) }
                install(CORS) {
                    anyHost()
                    allowHeader(HttpHeaders.ContentType)
                    allowHeader("X-Aura-Token")
                    allowMethod(HttpMethod.Get)
                    allowMethod(HttpMethod.Post)
                    allowMethod(HttpMethod.Delete)
                }
                install(WebSockets) {
                    pingPeriod = 15.seconds
                    timeout = 30.seconds
                }

                routing {
                    // Static SPA hosting from APK assets/web/
                    get("/") { serveAsset(call, "index.html") }
                    get("/manifest.json") { serveAsset(call, "manifest.json") }
                    get("/assets/{path...}") {
                        val rel = call.parameters.getAll("path")?.joinToString("/").orEmpty()
                        serveAsset(call, "assets/$rel")
                    }
                    // PWA root-level icons / favicon declared by manifest.json ("/icon-192.png", …).
                    // The SPA bundle keeps them at the asset root, so serve whitelisted image files.
                    get("/{file}") {
                        val file = call.parameters["file"].orEmpty()
                        val isStaticImage = file.isNotBlank() &&
                            !file.contains('/') &&
                            (file.endsWith(".png") || file.endsWith(".svg") ||
                                file.endsWith(".ico") || file.endsWith(".webmanifest"))
                        if (isStaticImage) {
                            serveAsset(call, file)
                        } else {
                            call.respond(HttpStatusCode.NotFound)
                        }
                    }

                    // Health & auth check
                    get("/api/ping") {
                        if (!isAuthorized(call)) return@get call.respond(HttpStatusCode.Unauthorized)
                        call.respond(GenericOkResponse(ok = true, message = "LunaGlass Ready"))
                    }

                    // Library search & browse
                    get("/api/library/search") {
                        if (!isAuthorized(call)) return@get call.respond(HttpStatusCode.Unauthorized)
                        val q = call.request.queryParameters["q"].orEmpty()
                        val tracks = repository.searchTracks(q)
                        call.respond(LibrarySearchResponse(tracks))
                    }

                    for (kind in listOf("albums", "artists", "folders", "tracks")) {
                        get("/api/library/$kind") {
                            if (!isAuthorized(call)) return@get call.respond(HttpStatusCode.Unauthorized)
                            val query = call.request.queryParameters
                            val rows = repository.visibleLibraryRows().filter { row ->
                                (query["sourceId"]?.let { it == row.sourceId } ?: true) &&
                                    (query["album"]?.let { it == row.album } ?: true) &&
                                    (query["artist"]?.let { it == row.artist } ?: true) &&
                                    (query["folder"]?.let { it == row.parentFolder } ?: true)
                            }
                            if (kind == "tracks") {
                                call.respond(rows.map { BrowseTrack(it.id, it.title, it.artist, it.album, it.durationMs) })
                            } else {
                                val counts = rows.groupingBy {
                                    when (kind) {
                                        "albums" -> it.album to it.sourceId
                                        "folders" -> it.parentFolder to it.sourceId
                                        else -> it.artist to null
                                    }
                                }.eachCount()
                                call.respond(counts.map { (key, count) ->
                                    BrowseGroup(key.first, key.second, count)
                                }.sortedBy { it.name.lowercase() })
                            }
                        }
                    }

                    // Sources CRUD & Test Connection
                    get("/api/sources") {
                        if (!isAuthorized(call)) return@get call.respond(HttpStatusCode.Unauthorized)
                        call.respond(repository.sourcesFlow.first())
                    }

                    post("/api/sources/test") {
                        if (!isAuthorized(call)) return@post call.respond(HttpStatusCode.Unauthorized)
                        val body = call.receive<SourceFormRequest>()
                        val result = repository.syncManager.testConnection(body.toEntity())
                        call.respond(
                            TestConnectionResponse(
                                success = result.isSuccess,
                                message = result.getOrElse { it.message ?: "连接失败" }
                            )
                        )
                    }

                    post("/api/sources") {
                        if (!isAuthorized(call)) return@post call.respond(HttpStatusCode.Unauthorized)
                        val body = call.receive<SourceFormRequest>()
                        val saved = repository.addAndScanSource(body.toEntity())
                        call.respond(saved)
                    }

                    delete("/api/sources/{id}") {
                        if (!isAuthorized(call)) return@delete call.respond(HttpStatusCode.Unauthorized)
                        val id = call.parameters["id"].orEmpty()
                        repository.deleteSource(id)
                        call.respond(GenericOkResponse(ok = true))
                    }

                    get("/api/scan/progress") {
                        if (!isAuthorized(call)) return@get call.respond(HttpStatusCode.Unauthorized)
                        call.respond(repository.syncManager.scanProgress.value)
                    }

                    // Mobile .lrc upload bound to current track
                    post("/api/lyrics/upload") {
                        if (!isAuthorized(call)) return@post call.respond(HttpStatusCode.Unauthorized)
                        val body = call.receive<LrcUploadRequest>()
                        repository.bindUploadedLyrics(body.trackId, body.lrcContent)
                        call.respond(GenericOkResponse(ok = true, message = "歌词已同步至电视"))
                    }

                    // Bidirectional WebSocket (< 200ms sync)
                    webSocket("/ws") {
                        val token = call.request.queryParameters["token"].orEmpty()
                        if (token.isBlank() || token != activeToken) {
                            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Invalid token"))
                            return@webSocket
                        }
                        wsSessions.add(this)
                        val frames = PlaybackFrames(json, call.request.queryParameters["progress"] == "1")
                        // StateFlow sends the initial snapshot and conflates slow clients independently.
                        val playbackJob = launch {
                            playbackEngine.playbackState.collect { send(Frame.Text(frames.encode(it))) }
                        }
                        val scanJob = launch {
                            repository.syncManager.scanProgress.collect {
                                send(Frame.Text(json.encodeToString(WsServerEvent("scan_progress", scan = it))))
                            }
                        }
                        try {
                            for (frame in incoming) {
                                if (token != activeToken) break
                                if (frame is Frame.Text) {
                                    handleWsCommand(frame.readText())
                                }
                            }
                        } finally {
                            playbackJob.cancel()
                            scanJob.cancel()
                            wsSessions.remove(this)
                        }
                    }
                }
            }.start(wait = false)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start Ktor server: ${t.message}", t)
        }
    }

    internal suspend fun handleWsCommand(rawText: String) {
        val cmd = parseWsCommand(json, rawText) ?: return
        withContext(mainDispatcher) {
            when (cmd.action) {
                "toggle" -> playbackEngine.togglePlayPause()
                "next" -> playbackEngine.next()
                "prev" -> playbackEngine.previous()
                "seek" -> cmd.positionMs?.let { playbackEngine.seekTo(it) }
                "volume" -> cmd.volumePercent?.let { playbackEngine.setVolumePercent(it) }
                "immersive" -> _remoteImmersiveToggle.tryEmit(Unit)
                "playTracks", "enqueueTracks" -> {
                    if (cmd.trackIds.isEmpty()) return@withContext
                    val visible = repository.allPlayableTracksFlow.first().associateBy { it.id }
                    val selected = cmd.trackIds.distinct().mapNotNull(visible::get)
                    if (selected.isEmpty()) return@withContext
                    if (cmd.action == "playTracks") playbackEngine.setQueueAndPlay(selected, 0)
                    else playbackEngine.enqueueGroupNext(selected)
                }
                "playTrack" -> cmd.trackId?.let { id ->
                    val all = repository.allPlayableTracksFlow.first()
                    val idx = all.indexOfFirst { it.id == id }
                    if (idx >= 0) playbackEngine.setQueueAndPlay(all, idx)
                }
                "enqueueNext" -> cmd.trackId?.let { id ->
                    repository.playableTrack(id)?.let { playbackEngine.enqueueNext(it) }
                }
                "queueMove" -> {
                    val from = cmd.fromIndex ?: return@withContext
                    val to = cmd.toIndex ?: return@withContext
                    playbackEngine.moveQueueItem(from, to)
                }
                "queueRemove" -> cmd.queueIndex?.let { playbackEngine.removeFromQueue(it) }
                "queueSkip" -> cmd.queueIndex?.let { playbackEngine.skipToQueueIndex(it) }
                "savePlaylist" -> {
                    val queue = playbackEngine.playbackState.value.queue
                    if (queue.isEmpty()) return@withContext
                    val name = cmd.playlistName?.trim()?.takeIf { it.isNotEmpty() } ?: "手机遥控歌单"
                    repository.saveQueueAsPlaylist(name, queue)
                }
            }
        }
    }

    private fun isAuthorized(call: ApplicationCall): Boolean {
        val qToken = call.request.queryParameters["token"]
        val hToken = call.request.headers["X-Aura-Token"]
        return activeToken.isNotEmpty() && (qToken == activeToken || hToken == activeToken)
    }

    /** Pre-flight check so a busy port surfaces as a friendly fallback instead of a crash. */
    private fun isPortAvailable(candidatePort: Int): Boolean = runCatching {
        ServerSocket().use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("0.0.0.0", candidatePort), 1)
        }
        true
    }.getOrDefault(false)

    private suspend fun serveAsset(call: ApplicationCall, relativePath: String) {
        val safePath = sanitizeAssetPath(relativePath)
        val bytes = runCatching {
            context.assets.open("web/$safePath").use { it.readBytes() }
        }.getOrNull()

        if (bytes == null) {
            call.respond(HttpStatusCode.NotFound, "Asset not found: $safePath")
            return
        }
        val contentType = when {
            safePath.endsWith(".html") -> ContentType.Text.Html
            safePath.endsWith(".js") -> ContentType.Application.JavaScript
            safePath.endsWith(".css") -> ContentType.Text.CSS
            safePath.endsWith(".json") -> ContentType.Application.Json
            safePath.endsWith(".svg") -> ContentType.Image.SVG
            safePath.endsWith(".png") -> ContentType.Image.PNG
            else -> ContentType.Application.OctetStream
        }
        call.respondBytes(bytes, contentType)
    }

    fun stop() = scheduleLifecycle {
        val engine = server
        server = null
        engine?.stop(500, 1500)
    }

    companion object {
        private const val TAG = "AuraWebServer"
        private const val PORT_FALLBACK_RANGE = 4
        const val DEFAULT_PORT = 8765
    }
}

/** Parses one WebSocket command frame; malformed JSON or wrong field types are ignored. */
internal fun parseWsCommand(json: Json, rawText: String): WsCommand? =
    runCatching { json.decodeFromString<WsCommand>(rawText) }.getOrNull()

/** Picks the first free port in the inclusive `[startPort, startPort + range]` window. */
internal fun selectAvailablePort(startPort: Int, range: Int, isAvailable: (Int) -> Boolean): Int? =
    (startPort..startPort + range).firstOrNull(isAvailable)

/**
 * Normalizes an asset-relative path into safe segments. Traversal segments are dropped rather
 * than resolved, so the result always stays inside the `web/` asset root. Unlike a naive
 * `replace("..", "")`, legitimate file names such as `app..js` are preserved.
 */
internal fun sanitizeAssetPath(relativePath: String): String =
    relativePath.replace('\\', '/')
        .split('/')
        .filter { it.isNotEmpty() && it != "." && it != ".." }
        .joinToString("/")

internal fun SourceFormRequest.toEntity(): SourceEntity {
    val normalizedType = type.trim().uppercase()
    return SourceEntity(
        id = id,
        name = name.ifBlank { "$normalizedType 音源" },
        type = normalizedType,
        host = host.trim(),
        port = port,
        shareOrRootPath = shareOrRootPath.trim(),
        username = username.trim(),
        password = password,
        domain = domain.trim()
    )
}
