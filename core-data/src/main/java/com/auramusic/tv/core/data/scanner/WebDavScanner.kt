package com.auramusic.tv.core.data.scanner

import android.net.Uri
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.db.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Two-stage WebDAV scanner:
 * - Stage 1: Fast PROPFIND directory tree traversal (detects both trailing-slash and <D:collection/> folders,
 *   resolves origin-relative hrefs cleanly without duplicating base path prefixes).
 * - Stage 2: Lazy tag enrichment during idle or upon playback via HTTP Range reads.
 */
@Singleton
class WebDavScanner @Inject constructor(
    private val okHttpClient: OkHttpClient
) {
    private val audioExtensions = setOf("flac", "wav", "mp3", "m4a", "aac", "ogg", "opus", "alac", "dsf", "dff", "ape")
    private val responseRegex = Regex("""<[^:>]*:?response\b[^>]*>([\s\S]*?)</[^:>]*:?response>""", RegexOption.IGNORE_CASE)
    private val hrefRegex = Regex("""<[^:>]*:?href[^>]*>([^<]+)</[^:>]*:?href>""", RegexOption.IGNORE_CASE)
    private val collectionRegex = Regex("""<[^:>]*:?collection\b""", RegexOption.IGNORE_CASE)

    suspend fun testConnection(source: SourceEntity): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url = buildInitialTargetUrl(source.host, source.shareOrRootPath)
            val req = Request.Builder()
                .url(url)
                .method("PROPFIND", propfindBody.toRequestBody("application/xml".toMediaType()))
                .header("Depth", "0")
                .applyAuth(source)
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (resp.code in 200..299 || resp.code == 207) {
                    "WebDAV 连接成功（HTTP ${resp.code}）"
                } else {
                    error("WebDAV 返回 HTTP ${resp.code}")
                }
            }
        }
    }

    /**
     * Stage 1: Traverses WebDAV folders via PROPFIND Depth=1 and builds the directory tree rapidly.
     */
    suspend fun scanStageOneDirectoryTree(
        source: SourceEntity,
        onProgress: (scanned: Int, currentPath: String) -> Unit
    ): List<TrackEntity> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<TrackEntity>()
        val initialUrl = buildInitialTargetUrl(source.host, source.shareOrRootPath)
        val parsedInitial = initialUrl.toHttpUrlOrNull() ?: return@withContext emptyList()
        val origin = buildOrigin(parsedInitial)
        val startPath = parsedInitial.encodedPath.let { Uri.decode(it) }.ifBlank { "/" }

        val queue = ArrayDeque<String>()
        queue.add(if (startPath.endsWith("/")) startPath else "$startPath/")
        val visited = mutableSetOf<String>()

        while (queue.isNotEmpty()) {
            val currentDir = queue.removeFirst()
            val normCurrent = currentDir.trimEnd('/').ifEmpty { "/" }
            if (!visited.add(normCurrent)) continue

            val url = buildUrlFromOrigin(origin, currentDir)
            val req = Request.Builder()
                .url(url)
                .method("PROPFIND", propfindBody.toRequestBody("application/xml".toMediaType()))
                .header("Depth", "1")
                .applyAuth(source)
                .build()

            val xml = runCatching {
                okHttpClient.newCall(req).execute().use { resp ->
                    if (resp.code in 200..299 || resp.code == 207) resp.body?.string().orEmpty() else ""
                }
            }.getOrDefault("")

            val blocks = responseRegex.findAll(xml).iterator()
            val entries = if (blocks.hasNext()) {
                blocks.asSequence().mapNotNull { match ->
                    val block = match.groupValues[1]
                    val rawHref = hrefRegex.find(block)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
                    val isCollection = collectionRegex.containsMatchIn(block)
                    rawHref to isCollection
                }
            } else {
                hrefRegex.findAll(xml).map { it.groupValues[1].trim() to false }
            }

            for ((href, isCollectionTag) in entries) {
                val decoded = Uri.decode(href)
                val normalized = if (decoded.startsWith("http://", true) || decoded.startsWith("https://", true)) {
                    Uri.parse(decoded).path.orEmpty()
                } else {
                    decoded
                }
                val normEntry = normalized.trimEnd('/').ifEmpty { "/" }
                if (normEntry == normCurrent) continue

                val isDir = isCollectionTag || normalized.endsWith("/")
                if (isDir) {
                    val nextDir = if (normalized.endsWith("/")) normalized else "$normalized/"
                    queue.add(nextDir)
                } else {
                    val fileName = normalized.substringAfterLast('/')
                    val ext = fileName.substringAfterLast('.', "").lowercase()
                    if (ext in audioExtensions) {
                        onProgress(tracks.size + 1, fileName)
                        val parentFolder = normalized.substringBeforeLast('/', "/").ifBlank { "/" }
                        val albumGuess = parentFolder.trim('/').substringAfterLast('/', "WebDAV 曲库").ifBlank { "WebDAV 曲库" }
                        val encodedPath = normalized.split("/").joinToString("/") { Uri.encode(it) }
                        val streamUri = "webdav://${source.id}$encodedPath"

                        tracks.add(
                            TrackEntity(
                                id = "${source.id}_${normalized.hashCode()}",
                                sourceId = source.id,
                                sourceType = SourceType.WEBDAV.name,
                                filePath = normalized,
                                parentFolder = parentFolder,
                                streamUri = streamUri,
                                title = fileName.substringBeforeLast('.'),
                                artist = "未知艺术家",
                                album = albumGuess,
                                durationMs = 0L,
                                codec = ext.uppercase(),
                                bitDepth = if (ext == "flac" || ext == "wav") 24 else 16,
                                sampleRateHz = 44100,
                                tagsEnriched = false
                            )
                        )
                    }
                }
            }
        }
        tracks
    }

    suspend fun enrichTrack(source: SourceEntity, track: TrackEntity): TrackEntity? =
        withContext(Dispatchers.IO) {
            val bytes = fetchHeaderBytes(source, track.filePath) ?: return@withContext null
            if (bytes.size < 8) return@withContext null

            val ext = track.filePath.substringAfterLast('.', "").lowercase()
            val meta = AudioHeaderParser.parseHeader(bytes, bytes.size, ext)

            track.copy(
                title = meta.title ?: track.title,
                artist = meta.artist ?: track.artist,
                album = meta.album ?: track.album,
                durationMs = if (meta.durationMs > 0L) meta.durationMs else track.durationMs,
                bitDepth = if (meta.bitDepth > 0) meta.bitDepth else track.bitDepth,
                sampleRateHz = if (meta.sampleRateHz > 0) meta.sampleRateHz else track.sampleRateHz,
                tagsEnriched = true
            )
        }

    suspend fun enrichPendingTracks(
        source: SourceEntity,
        tracks: List<TrackEntity>,
        throttleMs: Long = 80L,
        onEnriched: suspend (TrackEntity) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        var enriched = 0
        for (track in tracks) {
            val updated = enrichTrack(source, track)
            if (updated != null) {
                onEnriched(updated)
                enriched++
            }
            if (throttleMs > 0) delay(throttleMs)
        }
        enriched
    }

    private fun fetchHeaderBytes(source: SourceEntity, filePath: String): ByteArray? = runCatching {
        val initialUrl = buildInitialTargetUrl(source.host, source.shareOrRootPath)
        val parsed = initialUrl.toHttpUrlOrNull() ?: return@runCatching null
        val url = buildUrlFromOrigin(buildOrigin(parsed), filePath)
        val req = Request.Builder()
            .url(url)
            .header("Range", HEADER_RANGE)
            .applyAuth(source)
            .get()
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val stream = resp.body?.byteStream() ?: return@use null
            val buffer = ByteArray(HEADER_PROBE_BYTES)
            var total = 0
            while (total < buffer.size) {
                val read = stream.read(buffer, total, buffer.size - total)
                if (read <= 0) break
                total += read
            }
            if (total <= 0) null else buffer.copyOf(total)
        }
    }.getOrNull()

    private fun buildInitialTargetUrl(baseHost: String, rootPath: String): String {
        val cleanBase = SourceUrlNormalizer.normalizeHttpBase(baseHost, defaultHttpsPorts = setOf(443, 5006))
        val cleanRoot = rootPath.trim().trimStart('/')
        return if (cleanRoot.isEmpty()) cleanBase else "$cleanBase/$cleanRoot"
    }

    private fun buildOrigin(url: okhttp3.HttpUrl): String {
        val defaultPort = if (url.scheme.equals("https", true)) 443 else 80
        return if (url.port == defaultPort) "${url.scheme}://${url.host}" else "${url.scheme}://${url.host}:${url.port}"
    }

    private fun buildUrlFromOrigin(origin: String, decodedPath: String): String {
        val encodedPath = decodedPath.split("/").joinToString("/") { Uri.encode(it) }
        val normalized = if (encodedPath.startsWith("/")) encodedPath else "/$encodedPath"
        return "$origin$normalized"
    }

    private fun Request.Builder.applyAuth(source: SourceEntity): Request.Builder {
        if (source.username.isNotBlank()) {
            header("Authorization", Credentials.basic(source.username, source.password))
        }
        return this
    }

    private val propfindBody = """
        <?xml version="1.0" encoding="utf-8" ?>
        <D:propfind xmlns:D="DAV:">
          <D:prop><D:resourcetype/></D:prop>
        </D:propfind>
    """.trimIndent()

    companion object {
        private const val HEADER_PROBE_BYTES = 65_536
        private const val HEADER_RANGE = "bytes=0-65535"
    }
}
