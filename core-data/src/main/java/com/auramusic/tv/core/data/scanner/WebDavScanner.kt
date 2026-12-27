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
    /**
     * Test seam: [android.net.Uri] is a stubbed Android API in local JVM unit tests, so tests may
     * substitute a pure-JVM codec. Production always uses [AndroidWebDavUriCodec].
     */
    internal var uriCodec: WebDavUriCodec = AndroidWebDavUriCodec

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
        val startPath = parsedInitial.encodedPath.let { uriCodec.decode(it) }.ifBlank { "/" }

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
                val normalized = resolveEntryPath(href, currentDir) ?: continue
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
                        val encodedPath = normalized.split("/").joinToString("/") { uriCodec.encode(it) }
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
                replayGainTrackDb = meta.replayGainTrackDb,
                replayGainAlbumDb = meta.replayGainAlbumDb,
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
        if (cleanRoot.isEmpty()) return cleanBase
        // User-entered base folders may contain spaces, CJK, '#' or '?'. OkHttp would otherwise
        // treat '#'/'?' as fragment/query delimiters and silently scan the wrong folder. Existing
        // percent escapes (e.g. pasted from a browser) are preserved to avoid double encoding.
        return "$cleanBase/${encodePathPreservingEscapes(cleanRoot)}"
    }

    /**
     * Resolves a PROPFIND href to a decoded absolute server path.
     * Handles absolute URLs, absolute paths, relative references (resolved against [currentDir]),
     * XML entities and percent-encoded '#'/'?' inside file names.
     */
    private fun resolveEntryPath(rawHref: String, currentDir: String): String? {
        val href = decodeXmlEntities(rawHref.trim())
        if (href.isEmpty()) return null
        val isAbsoluteUrl = href.startsWith("http://", ignoreCase = true) ||
            href.startsWith("https://", ignoreCase = true)
        val encodedPath = if (isAbsoluteUrl) {
            // Extract the encoded path BEFORE percent-decoding: a %23 ('#') or %3F ('?') in a
            // file name must stay part of the path instead of becoming a fragment/query delimiter.
            uriCodec.encodedPathOf(href)
        } else {
            href.substringBefore('?').substringBefore('#')
        }
        val decodedPath = uriCodec.decode(encodedPath)
        if (decodedPath.isEmpty()) return null
        val absolute = when {
            isAbsoluteUrl -> decodedPath
            decodedPath.startsWith("/") -> decodedPath
            else -> {
                val base = if (currentDir.startsWith("/")) currentDir else "/$currentDir"
                val baseWithSlash = if (base.endsWith("/")) base else "$base/"
                baseWithSlash + decodedPath
            }
        }
        return normalizeWebDavPath(absolute)
    }

    private fun normalizeWebDavPath(path: String): String {
        val segments = ArrayList<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments.add(segment)
            }
        }
        val trailingSlash = path.endsWith("/") || path.endsWith("/.") || path.endsWith("/..") || segments.isEmpty()
        val joined = segments.joinToString("/")
        return if (trailingSlash && joined.isNotEmpty()) "/$joined/" else "/$joined"
    }

    private fun encodePathPreservingEscapes(path: String): String =
        path.split("/").joinToString("/") { segment ->
            if (segment.isEmpty()) return@joinToString ""
            val out = StringBuilder()
            var literalStart = 0
            var i = 0
            while (i < segment.length) {
                if (segment[i] == '%' && i + 2 < segment.length &&
                    isHexDigit(segment[i + 1]) && isHexDigit(segment[i + 2])
                ) {
                    if (literalStart < i) out.append(uriCodec.encode(segment.substring(literalStart, i)))
                    out.append(segment, i, i + 3)
                    i += 3
                    literalStart = i
                } else {
                    i++
                }
            }
            if (literalStart < segment.length) out.append(uriCodec.encode(segment.substring(literalStart)))
            out.toString()
        }

    private fun isHexDigit(c: Char): Boolean =
        c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun decodeXmlEntities(value: String): String {
        if ('&' !in value) return value
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '&') {
                val end = value.indexOf(';', i + 1)
                if (end > i + 1 && end - i <= 12) {
                    val decoded = decodeXmlEntity(value.substring(i + 1, end))
                    if (decoded != null) {
                        out.append(decoded)
                        i = end + 1
                        continue
                    }
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun decodeXmlEntity(entity: String): String? {
        when (entity) {
            "amp" -> return "&"
            "lt" -> return "<"
            "gt" -> return ">"
            "quot" -> return "\""
            "apos" -> return "'"
        }
        if (!entity.startsWith("#")) return null
        val codePoint = if (entity.startsWith("#x", ignoreCase = true)) {
            entity.substring(2).toIntOrNull(16)
        } else {
            entity.substring(1).toIntOrNull()
        } ?: return null
        if (!Character.isValidCodePoint(codePoint)) return null
        return String(Character.toChars(codePoint))
    }

    private fun buildOrigin(url: okhttp3.HttpUrl): String {
        val defaultPort = if (url.scheme.equals("https", true)) 443 else 80
        return if (url.port == defaultPort) "${url.scheme}://${url.host}" else "${url.scheme}://${url.host}:${url.port}"
    }

    private fun buildUrlFromOrigin(origin: String, decodedPath: String): String {
        val encodedPath = decodedPath.split("/").joinToString("/") { uriCodec.encode(it) }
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

/**
 * Small abstraction over the Android [Uri] codec so the WebDAV scanner's pure path logic can be
 * exercised by local JVM tests, where android.net.Uri is not implemented.
 */
internal interface WebDavUriCodec {
    fun decode(value: String): String
    fun encode(value: String): String
    fun encodedPathOf(absoluteUrl: String): String
}

private object AndroidWebDavUriCodec : WebDavUriCodec {
    override fun decode(value: String): String = Uri.decode(value)
    override fun encode(value: String): String = Uri.encode(value)
    override fun encodedPathOf(absoluteUrl: String): String = Uri.parse(absoluteUrl).encodedPath.orEmpty()
}
