package com.auramusic.tv.core.data.scanner

import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.db.TrackEntity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Local JVM tests for [WebDavScanner]. Android's Uri codec is replaced with a pure-JVM
 * implementation (see [WebDavScanner.uriCodec]) and OkHttp is backed by an in-process fake server.
 */
class WebDavScannerTest {

    // region fake server + pure JVM Uri codec

    private class FakeDavServer : Interceptor {
        data class Route(
            val code: Int = 207,
            val body: ByteArray = ByteArray(0),
            val failure: IOException? = null
        )

        val routes = mutableMapOf<String, Route>()
        val requests = mutableListOf<Request>()

        fun route(path: String, body: String = "", code: Int = 207, failure: IOException? = null) {
            routes[path] = Route(code, body.toByteArray(Charsets.UTF_8), failure)
        }

        fun routeBytes(path: String, body: ByteArray, code: Int = 207) {
            routes[path] = Route(code, body, null)
        }

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            requests += request
            val route = routes[decodedPath(request.url)] ?: Route(code = 404)
            route.failure?.let { throw it }
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(route.code)
                .message("fake")
                .body(route.body.toResponseBody("application/xml".toMediaType()))
                .build()
        }

        companion object {
            fun decodedPath(url: HttpUrl): String = "/" + url.pathSegments.joinToString("/")
        }
    }

    private object JvmUriCodec : WebDavUriCodec {
        private const val HEX = "0123456789ABCDEF"
        private const val ALLOWED = "_-!.~'()*"

        override fun encode(value: String): String {
            val out = StringBuilder()
            for (byte in value.toByteArray(Charsets.UTF_8)) {
                val v = byte.toInt() and 0xFF
                val c = v.toChar()
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in ALLOWED) {
                    out.append(c)
                } else {
                    out.append('%').append(HEX[v ushr 4]).append(HEX[v and 0x0F])
                }
            }
            return out.toString()
        }

        override fun decode(value: String): String {
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '%' && i + 2 < value.length) {
                    val hi = hex(value[i + 1])
                    val lo = hex(value[i + 2])
                    if (hi >= 0 && lo >= 0) {
                        out.write((hi shl 4) or lo)
                        i += 3
                        continue
                    }
                }
                if (c.code < 0x80) {
                    out.write(c.code)
                    i++
                } else {
                    val count = if (Character.isHighSurrogate(c) && i + 1 < value.length) 2 else 1
                    out.write(value.substring(i, i + count).toByteArray(Charsets.UTF_8))
                    i += count
                }
            }
            return out.toString(Charsets.UTF_8.name())
        }

        private fun hex(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        override fun encodedPathOf(absoluteUrl: String): String =
            absoluteUrl.toHttpUrlOrNull()?.encodedPath.orEmpty()
    }

    private fun scanner(server: FakeDavServer): WebDavScanner =
        WebDavScanner(OkHttpClient.Builder().addInterceptor(server).build()).also {
            it.uriCodec = JvmUriCodec
        }

    private fun source(
        host: String = "http://nas.local:5000",
        root: String = "dav/音乐 库",
        username: String = "user",
        password: String = "p@ss"
    ) = SourceEntity(
        id = "src-1",
        name = "NAS",
        type = "WEBDAV",
        host = host,
        shareOrRootPath = root,
        username = username,
        password = password
    )

    private fun responseBlock(href: String, collection: Boolean = false): String {
        val resourceType = if (collection) "<D:collection/>" else ""
        return "<D:response><D:href>$href</D:href><D:propstat><D:prop>" +
            "<D:resourcetype>$resourceType</D:resourcetype></D:prop></D:propstat></D:response>"
    }

    private fun multistatus(vararg blocks: String): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:multistatus xmlns:D=\"DAV:\">" +
            blocks.joinToString("") + "</D:multistatus>"

    // endregion

    // region scanStageOneDirectoryTree

    @Test
    fun `scan traverses encoded paths entities and absolute hrefs`() = runBlocking {
        val server = FakeDavServer()
        val base = "/dav/音乐 库"
        server.route(
            "$base/",
            multistatus(
                responseBlock("/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/", collection = true),
                responseBlock("/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/", collection = true),
                responseBlock("/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Root%20Song.mp3")
            )
        )
        server.route(
            "$base/Album One/",
            multistatus(
                responseBlock("/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/", collection = true),
                responseBlock("/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/%E5%A4%9C%E6%9B%B2.flac"),
                responseBlock("http://nas.local:5000/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/Track%20%231%3F.mp3"),
                responseBlock("/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/Rock%20&amp;%20Roll.wav"),
                responseBlock("/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/cover.jpg"),
                responseBlock("/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/Disc%202", collection = true)
            )
        )
        server.route(
            "$base/Album One/Disc 2/",
            multistatus(
                responseBlock("/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/Disc%202/Bonus.opus")
            )
        )
        val scanner = scanner(server)
        val progress = mutableListOf<Pair<Int, String>>()

        val tracks = scanner.scanStageOneDirectoryTree(source()) { scanned, path -> progress += scanned to path }

        assertEquals(
            listOf(
                "/dav/音乐 库/Root Song.mp3",
                "/dav/音乐 库/Album One/夜曲.flac",
                "/dav/音乐 库/Album One/Track #1?.mp3",
                "/dav/音乐 库/Album One/Rock & Roll.wav",
                "/dav/音乐 库/Album One/Disc 2/Bonus.opus"
            ),
            tracks.map { it.filePath }
        )
        assertEquals(
            listOf(
                1 to "Root Song.mp3",
                2 to "夜曲.flac",
                3 to "Track #1?.mp3",
                4 to "Rock & Roll.wav",
                5 to "Bonus.opus"
            ),
            progress
        )
        assertEquals(
            listOf(
                "/dav/音乐 库",
                "/dav/音乐 库/Album One",
                "/dav/音乐 库/Album One",
                "/dav/音乐 库/Album One",
                "/dav/音乐 库/Album One/Disc 2"
            ),
            tracks.map { it.parentFolder }
        )

        val flac = tracks.first { it.title == "夜曲" }
        assertEquals("未知艺术家", flac.artist)
        assertEquals("Album One", flac.album)
        assertEquals("FLAC", flac.codec)
        assertEquals(24, flac.bitDepth)
        assertEquals(44_100, flac.sampleRateHz)
        assertEquals(0L, flac.durationMs)
        assertEquals("WEBDAV", flac.sourceType)
        assertEquals("src-1", flac.sourceId)
        assertFalse(flac.tagsEnriched)
        assertEquals(
            "webdav://src-1/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/%E5%A4%9C%E6%9B%B2.flac",
            flac.streamUri
        )

        val special = tracks.first { it.title == "Track #1?" }
        assertEquals("MP3", special.codec)
        assertEquals(16, special.bitDepth)
        assertEquals(
            "webdav://src-1/dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93/Album%20One/Track%20%231%3F.mp3",
            special.streamUri
        )

        val entity = tracks.first { it.title == "Rock & Roll" }
        assertEquals("WAV", entity.codec)
        assertEquals(24, entity.bitDepth)
        assertEquals("Disc 2", tracks.first { it.title == "Bonus" }.album)
        assertEquals("OPUS", tracks.first { it.title == "Bonus" }.codec)

        assertEquals(3, server.requests.size)
        assertTrue(server.requests.all { it.method == "PROPFIND" })
        assertTrue(server.requests.all { it.header("Depth") == "1" })
        assertEquals(
            listOf("/dav/音乐 库/", "/dav/音乐 库/Album One/", "/dav/音乐 库/Album One/Disc 2/"),
            server.requests.map { FakeDavServer.decodedPath(it.url) }
        )
        assertTrue(server.requests.all { it.header("Authorization") == Credentials.basic("user", "p@ss") })
    }

    @Test
    fun `scan resolves relative hrefs against the current directory`() = runBlocking {
        val server = FakeDavServer()
        server.route(
            "/dav/base/",
            multistatus(
                responseBlock("."),
                responseBlock("Album%20One/", collection = true),
                responseBlock("Album%20One/%E5%A4%9C%E6%9B%B2.flac"),
                responseBlock("../shared/song.flac"),
                responseBlock("./top.flac"),
                responseBlock("../up/", collection = true)
            )
        )
        server.route("/dav/base/Album One/", multistatus(responseBlock("sub/deep.flac")))
        val scanner = scanner(server)

        val tracks = scanner.scanStageOneDirectoryTree(source(root = "dav/base")) { _, _ -> }

        assertEquals(
            setOf(
                "/dav/base/top.flac",
                "/dav/base/Album One/夜曲.flac",
                "/dav/shared/song.flac",
                "/dav/base/Album One/sub/deep.flac"
            ),
            tracks.map { it.filePath }.toSet()
        )
        assertEquals(
            setOf("/dav/base/", "/dav/base/Album One/", "/dav/up/"),
            server.requests.map { FakeDavServer.decodedPath(it.url) }.toSet()
        )
        val flac = tracks.first { it.title == "夜曲" }
        assertEquals("/dav/base/Album One", flac.parentFolder)
        assertEquals(
            "webdav://src-1/dav/base/Album%20One/%E5%A4%9C%E6%9B%B2.flac",
            flac.streamUri
        )
        assertEquals("shared", tracks.first { it.title == "song" }.album)
        assertEquals("base", tracks.first { it.title == "top" }.album)
    }

    @Test
    fun `scan encodes base folders with hash question and percent while preserving escapes`() = runBlocking {
        val server = FakeDavServer()
        val scanner = scanner(server)

        server.route("/dav/音乐 库/#1/", multistatus(responseBlock("song.flac")))
        val special = scanner.scanStageOneDirectoryTree(source(root = "dav/音乐 库/#1")) { _, _ -> }
        assertEquals(listOf("/dav/音乐 库/#1/song.flac"), special.map { it.filePath })
        assertEquals("/dav/音乐 库/#1/", FakeDavServer.decodedPath(server.requests.single().url))

        server.route("/dav/音乐 库/", multistatus(responseBlock("encoded.flac")))
        val preEncoded = scanner.scanStageOneDirectoryTree(
            source(root = "dav/%E9%9F%B3%E4%B9%90%20%E5%BA%93")
        ) { _, _ -> }
        assertEquals(listOf("/dav/音乐 库/encoded.flac"), preEncoded.map { it.filePath })
        assertEquals("/dav/音乐 库/", FakeDavServer.decodedPath(server.requests.last().url))

        server.route("/dav/100%/", multistatus(responseBlock("pct.flac")))
        val percent = scanner.scanStageOneDirectoryTree(source(root = "dav/100%")) { _, _ -> }
        assertEquals(listOf("/dav/100%/pct.flac"), percent.map { it.filePath })
        assertEquals("/dav/100%/", FakeDavServer.decodedPath(server.requests.last().url))
    }

    @Test
    fun `scan tolerates empty error json and network failures`() = runBlocking {
        val server = FakeDavServer()
        val scanner = scanner(server)
        val scan = suspend { scanner.scanStageOneDirectoryTree(source(root = "dav/base")) { _, _ -> } }

        server.route("/dav/base/", body = "", code = 207)
        assertTrue(scan().isEmpty())

        server.route("/dav/base/", multistatus(responseBlock("should-not.flac")), code = 500)
        assertTrue(scan().isEmpty())

        server.route("/dav/base/", "{\"files\":[\"a.flac\"]}", code = 207)
        assertTrue(scan().isEmpty())

        server.route("/dav/base/", failure = IOException("timeout"))
        assertTrue(scan().isEmpty())

        server.route(
            "/dav/base/",
            "<D:multistatus><D:response><D:propstat/></D:response></D:multistatus>"
        )
        assertTrue(scan().isEmpty())

        // A failing subdirectory must not discard files found in sibling folders.
        server.route(
            "/dav/base/",
            multistatus(responseBlock("/dav/base/ok.flac"), responseBlock("/dav/base/bad/", collection = true))
        )
        server.route("/dav/base/bad/", failure = IOException("timeout"))
        assertEquals(listOf("/dav/base/ok.flac"), scan().map { it.filePath })
    }

    @Test
    fun `scan falls back to bare hrefs and terminates on cyclic listings`() = runBlocking {
        val server = FakeDavServer()
        server.route(
            "/dav/base/",
            """
            <multistatus xmlns="DAV:">
              <href>/dav/base/</href>
              <href>/dav/base/sub/</href>
              <href>/dav/base/one.flac</href>
              <href>relative.mp3</href>
            </multistatus>
            """.trimIndent()
        )
        server.route(
            "/dav/base/sub/",
            """
            <multistatus xmlns="DAV:">
              <href>/dav/base/</href>
              <href>/dav/base/sub/</href>
              <href>/dav/base/sub/loop.ogg</href>
            </multistatus>
            """.trimIndent()
        )
        val scanner = scanner(server)

        val tracks = scanner.scanStageOneDirectoryTree(source(root = "dav/base")) { _, _ -> }

        assertEquals(
            setOf("/dav/base/one.flac", "/dav/base/relative.mp3", "/dav/base/sub/loop.ogg"),
            tracks.map { it.filePath }.toSet()
        )
        assertEquals(2, server.requests.size)
        assertEquals(
            listOf("/dav/base/", "/dav/base/sub/"),
            server.requests.map { FakeDavServer.decodedPath(it.url) }
        )
    }

    @Test
    fun `scan treats collection tags and trailing slashes as directories`() = runBlocking {
        val server = FakeDavServer()
        server.route(
            "/dav/base/",
            multistatus(
                responseBlock("/dav/base/tagged", collection = true),
                responseBlock("/dav/base/slashed/"),
                responseBlock("/dav/base/not-audio.txt")
            )
        )
        server.route("/dav/base/tagged/", multistatus(responseBlock("/dav/base/tagged/a.flac")))
        server.route("/dav/base/slashed/", multistatus(responseBlock("/dav/base/slashed/b.mp3")))
        val scanner = scanner(server)

        val tracks = scanner.scanStageOneDirectoryTree(source(root = "dav/base")) { _, _ -> }

        assertEquals(
            setOf("/dav/base/tagged/a.flac", "/dav/base/slashed/b.mp3"),
            tracks.map { it.filePath }.toSet()
        )
        assertEquals(3, server.requests.size)
    }

    // endregion

    // region testConnection

    @Test
    fun `testConnection reports status and sends PROPFIND with optional auth`() = runBlocking {
        val server = FakeDavServer()
        server.route("/dav/base", multistatus(), code = 207)
        val scanner = scanner(server)

        val ok = scanner.testConnection(source(root = "dav/base"))
        assertTrue(ok.isSuccess)
        assertTrue(ok.getOrThrow().contains("207"))
        val request = server.requests.last()
        assertEquals("PROPFIND", request.method)
        assertEquals("0", request.header("Depth"))
        assertEquals(Credentials.basic("user", "p@ss"), request.header("Authorization"))
        assertEquals("/dav/base", FakeDavServer.decodedPath(request.url))

        server.route("/dav/base", "", code = 401)
        val unauthorized = scanner.testConnection(source(root = "dav/base"))
        assertTrue(unauthorized.isFailure)
        assertTrue(unauthorized.exceptionOrNull()!!.message!!.contains("HTTP 401"))

        server.route("/dav/base", failure = IOException("timeout"))
        assertTrue(scanner.testConnection(source(root = "dav/base")).isFailure)

        server.route("/dav/base", "", code = 200)
        assertTrue(scanner.testConnection(source(root = "dav/base", username = "", password = "")).isSuccess)
        assertNull(server.requests.last().header("Authorization"))

        assertTrue(scanner.testConnection(source(host = "   ", root = "dav/base")).isFailure)
    }

    // endregion

    // region enrichTrack / enrichPendingTracks

    private fun leInt(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte()
    )

    private fun flacHeader(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        val sampleRate = 96_000
        val bitDepth = 24
        val totalSamples = 96_000L * 214
        val streamInfo = ByteArray(34)
        streamInfo[10] = ((sampleRate ushr 12) and 0xFF).toByte()
        streamInfo[11] = ((sampleRate ushr 4) and 0xFF).toByte()
        streamInfo[12] = (((sampleRate and 0x0F) shl 4) or (1 shl 1) or
            (((bitDepth - 1) ushr 4) and 0x01)).toByte()
        streamInfo[13] = ((((bitDepth - 1) and 0x0F) shl 4) or
            ((totalSamples ushr 32) and 0x0F).toInt()).toByte()
        streamInfo[14] = ((totalSamples ushr 24) and 0xFF).toByte()
        streamInfo[15] = ((totalSamples ushr 16) and 0xFF).toByte()
        streamInfo[16] = ((totalSamples ushr 8) and 0xFF).toByte()
        streamInfo[17] = (totalSamples and 0xFF).toByte()
        out.write(byteArrayOf(0x00, 0x00, 0x00, 34))
        out.write(streamInfo)

        val comments = listOf("TITLE=Midnight", "ARTIST=Aura", "ALBUM=Sessions")
        val payload = ByteArrayOutputStream()
        val vendor = "test".toByteArray(Charsets.UTF_8)
        payload.write(leInt(vendor.size))
        payload.write(vendor)
        payload.write(leInt(comments.size))
        comments.forEach { entry ->
            val bytes = entry.toByteArray(Charsets.UTF_8)
            payload.write(leInt(bytes.size))
            payload.write(bytes)
        }
        val vorbis = payload.toByteArray()
        out.write(byteArrayOf(0x84.toByte(), 0x00, 0x00, vorbis.size.toByte()))
        out.write(vorbis)
        return out.toByteArray()
    }

    private fun track(
        path: String = "/dav/音乐 库/Album One/夜曲.flac",
        parentFolder: String = "/dav/音乐 库/Album One"
    ) = TrackEntity(
        id = "t1",
        sourceId = "src-1",
        sourceType = "WEBDAV",
        filePath = path,
        parentFolder = parentFolder,
        streamUri = "webdav://src-1$path",
        title = "夜曲",
        artist = "未知艺术家",
        album = "Album One",
        durationMs = 0L,
        codec = "FLAC",
        bitDepth = 24,
        sampleRateHz = 44_100,
        tagsEnriched = false
    )

    @Test
    fun `enrichTrack reads ranged FLAC header and merges tags`() = runBlocking {
        val server = FakeDavServer()
        val path = "/dav/音乐 库/Album One/夜曲 #1?.flac"
        server.routeBytes(path, flacHeader(), code = 206)
        val scanner = scanner(server)

        val updated = scanner.enrichTrack(source(), track(path = path))!!

        assertEquals("Midnight", updated.title)
        assertEquals("Aura", updated.artist)
        assertEquals("Sessions", updated.album)
        assertEquals(214_000L, updated.durationMs)
        assertEquals(96_000, updated.sampleRateHz)
        assertEquals(24, updated.bitDepth)
        assertTrue(updated.tagsEnriched)
        assertEquals("t1", updated.id)
        assertEquals("webdav://src-1$path", updated.streamUri)

        val request = server.requests.single()
        assertEquals("GET", request.method)
        assertEquals("bytes=0-65535", request.header("Range"))
        assertEquals(Credentials.basic("user", "p@ss"), request.header("Authorization"))
        assertEquals(path, FakeDavServer.decodedPath(request.url))
    }

    @Test
    fun `enrichTrack returns null on errors and keeps existing fields for unparseable headers`() = runBlocking {
        val server = FakeDavServer()
        val scanner = scanner(server)
        val path = "/dav/base/song.flac"
        val existing = track(path = path, parentFolder = "/dav/base")

        server.route(path, "", code = 404)
        assertNull(scanner.enrichTrack(source(root = "dav/base"), existing))
        server.route(path, "err", code = 500)
        assertNull(scanner.enrichTrack(source(root = "dav/base"), existing))
        server.route(path, "", code = 206)
        assertNull(scanner.enrichTrack(source(root = "dav/base"), existing))
        server.route(path, "1234567", code = 206)
        assertNull(scanner.enrichTrack(source(root = "dav/base"), existing))
        server.route(path, failure = IOException("timeout"))
        assertNull(scanner.enrichTrack(source(root = "dav/base"), existing))

        // >= 8 bytes but not a FLAC stream: fallback metadata keeps the track's own fields.
        server.route(path, "not-a-flac-header", code = 206)
        val updated = scanner.enrichTrack(source(root = "dav/base"), existing)!!
        assertEquals("夜曲", updated.title)
        assertEquals("未知艺术家", updated.artist)
        assertEquals("Album One", updated.album)
        assertEquals(0L, updated.durationMs)
        assertEquals(16, updated.bitDepth)
        assertEquals(44_100, updated.sampleRateHz)
        assertTrue(updated.tagsEnriched)
    }

    @Test
    fun `enrichTrack accepts full 200 responses and only probes the header window`() = runBlocking {
        val server = FakeDavServer()
        val path = "/dav/base/big.flac"
        server.routeBytes(path, flacHeader() + ByteArray(200_000), code = 200)
        val scanner = scanner(server)

        val updated = scanner.enrichTrack(source(root = "dav/base"), track(path = path, parentFolder = "/dav/base"))!!

        assertEquals("Midnight", updated.title)
        assertEquals(214_000L, updated.durationMs)
        assertEquals("bytes=0-65535", server.requests.single().header("Range"))
    }

    @Test
    fun `enrichPendingTracks counts successes and stops when cancelled`() = runBlocking {
        val server = FakeDavServer()
        val header = flacHeader()
        server.routeBytes("/dav/base/ok1.flac", header, code = 206)
        server.routeBytes("/dav/base/ok2.flac", header, code = 206)
        val tracks = listOf(
            track(path = "/dav/base/ok1.flac", parentFolder = "/dav/base"),
            track(path = "/dav/base/missing.flac", parentFolder = "/dav/base"),
            track(path = "/dav/base/ok2.flac", parentFolder = "/dav/base")
        )
        val scanner = scanner(server)
        val received = mutableListOf<TrackEntity>()

        val count = scanner.enrichPendingTracks(
            source(root = "dav/base"),
            tracks,
            throttleMs = 0L
        ) { received += it }

        assertEquals(2, count)
        assertEquals(
            listOf("/dav/base/ok1.flac", "/dav/base/ok2.flac"),
            received.map { it.filePath }
        )
        assertTrue(received.all { it.tagsEnriched && it.title == "Midnight" })

        // Cancellation during the throttle delay must stop the loop.
        val completed = withTimeoutOrNull(300L) {
            scanner.enrichPendingTracks(
                source(root = "dav/base"),
                tracks,
                throttleMs = 5_000L
            ) { }
        }
        assertNull(completed)
    }

    // endregion
}
