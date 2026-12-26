package com.auramusic.tv.core.data.scanner

import com.auramusic.tv.core.data.db.SourceEntity
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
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
import java.security.MessageDigest

/**
 * Local JVM tests for [SubsonicClient] using an in-process OkHttp interceptor as the server.
 */
class SubsonicClientTest {

    private fun newClient(handler: (Request) -> Response): Pair<SubsonicClient, MutableList<Request>> {
        val requests = mutableListOf<Request>()
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            handler(request)
        }.build()
        return SubsonicClient(okHttp) to requests
    }

    private fun response(request: Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("fake")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun source(
        host: String = "http://nas.local:4533",
        username: String = "user",
        password: String = "p@ss"
    ) = SourceEntity(
        id = "sub-1",
        name = "Navidrome",
        type = "SUBSONIC",
        host = host,
        username = username,
        password = password
    )

    private fun md5(input: String): String = MessageDigest.getInstance("MD5")
        .digest(input.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun albumListJson(ids: List<Int>): String {
        val albums = ids.joinToString(",") { """{"id":"a$it","name":"Album $it"}""" }
        return """{"subsonic-response":{"status":"ok","albumList2":{"album":[$albums]}}}"""
    }

    private fun albumDetailJson(albumId: String): String =
        """{"subsonic-response":{"status":"ok","album":{"song":[{"id":"s-$albumId","title":"Title $albumId","artist":"Artist","album":"Album","duration":123,"suffix":"flac","bitDepth":24,"samplingRate":96000,"path":"Artist/Album/song.flac","coverArt":"cover-$albumId"}]}}}"""

    // region ping

    @Test
    fun `ping signs request with a per-request salt and reports server info`() = runBlocking {
        val (client, requests) = newClient { request ->
            response(
                request,
                """{"subsonic-response":{"status":"ok","type":"navidrome","serverVersion":"0.53.3"}}"""
            )
        }

        val result = client.ping(source(username = "露娜 user", password = "密 码&"))

        assertEquals("连接成功（navidrome 0.53.3）", result.getOrThrow())
        val url = requests.single().url
        assertEquals("/rest/ping.view", url.encodedPath)
        assertEquals("露娜 user", url.queryParameter("u"))
        assertEquals("1.16.1", url.queryParameter("v"))
        assertEquals("AuraMusicTV", url.queryParameter("c"))
        assertEquals("json", url.queryParameter("f"))
        val salt = url.queryParameter("s")!!
        assertEquals(8, salt.length)
        assertEquals(md5("密 码&$salt"), url.queryParameter("t"))
        assertEquals("nas.local", url.host)
        assertEquals(4533, url.port)
        assertEquals("http", url.scheme)
    }

    @Test
    fun `ping falls back across schemes and reports API errors`() = runBlocking {
        val attempts = mutableListOf<String>()
        val (fallback, fallbackRequests) = newClient { request ->
            attempts += request.url.scheme
            if (request.url.scheme == "http") {
                response(request, "unavailable", code = 503)
            } else {
                response(request, """{"subsonic-response":{"status":"ok","type":null,"serverVersion":null}}""")
            }
        }

        val fallbackResult = fallback.ping(source(host = "nas.local:4533"))

        assertTrue(fallbackResult.isSuccess)
        assertEquals(listOf("http", "https"), attempts)
        assertEquals(2, fallbackRequests.size)
        val message = fallbackResult.getOrThrow()
        assertTrue(message.contains("Subsonic"))
        assertFalse(message.contains("null"))

        val (explicitHttps, httpsRequests) = newClient { request -> response(request, "nope", code = 500) }
        assertTrue(explicitHttps.ping(source(host = "https://nas.local:4533")).isFailure)
        assertEquals(1, httpsRequests.size)
        assertEquals("https", httpsRequests.single().url.scheme)

        val (apiError, apiRequests) = newClient { request ->
            response(
                request,
                """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}"""
            )
        }
        val failed = apiError.ping(source())
        assertTrue(failed.isFailure)
        assertEquals("Wrong username or password", failed.exceptionOrNull()!!.message)
        assertEquals(1, apiRequests.size)

        val (noMessage, _) = newClient { request -> response(request, """{"subsonic-response":{"status":"failed"}}""") }
        assertEquals("用户名或密码错误", noMessage.ping(source()).exceptionOrNull()!!.message)

        val (badJson, _) = newClient { request -> response(request, "not json") }
        assertTrue(badJson.ping(source()).isFailure)

        val (wrongEnvelope, _) = newClient { request -> response(request, """{"status":"ok"}""") }
        assertTrue(wrongEnvelope.ping(source()).isFailure)

        val (emptyBody, _) = newClient { request -> response(request, "") }
        assertTrue(emptyBody.ping(source()).isFailure)
    }

    // endregion

    // region syncLibrary

    @Test
    fun `syncLibrary paginates albums and maps songs with auth`() = runBlocking {
        val listOffsets = mutableListOf<String>()
        val detailIds = mutableListOf<String>()
        val (client, requests) = newClient { request ->
            when (request.url.encodedPath) {
                "/rest/getAlbumList2.view" -> {
                    val offset = request.url.queryParameter("offset")!!
                    listOffsets += offset
                    when (offset) {
                        "0" -> response(request, albumListJson((0 until 100).toList()))
                        "100" -> response(request, albumListJson(listOf(100)))
                        else -> response(request, albumListJson(emptyList()))
                    }
                }
                "/rest/getAlbum.view" -> {
                    val id = request.url.queryParameter("id")!!
                    detailIds += id
                    response(request, albumDetailJson(id))
                }
                else -> response(request, "", code = 404)
            }
        }
        val progress = mutableListOf<Pair<Int, String>>()

        val tracks = client.syncLibrary(source()) { count, album -> progress += count to album }

        assertEquals(101, tracks.size)
        assertEquals(listOf("0", "100"), listOffsets)
        assertEquals(101, detailIds.size)
        assertEquals("a0", detailIds.first())
        assertEquals("a100", detailIds.last())
        assertEquals(101, progress.size)
        assertEquals(0 to "Album 0", progress.first())
        assertEquals(1 to "Album 1", progress[1])
        assertEquals(100 to "Album 100", progress.last())

        val listRequest = requests.first { it.url.encodedPath == "/rest/getAlbumList2.view" }
        assertEquals("alphabeticalByName", listRequest.url.queryParameter("type"))
        assertEquals("100", listRequest.url.queryParameter("size"))
        assertEquals("0", listRequest.url.queryParameter("offset"))
        assertEquals("json", listRequest.url.queryParameter("f"))

        val first = tracks.first()
        assertEquals("sub-1_sub_s-a0", first.id)
        assertEquals("sub-1", first.sourceId)
        assertEquals("SUBSONIC", first.sourceType)
        assertEquals("Artist/Album/song.flac", first.filePath)
        assertEquals("Artist/Album", first.parentFolder)
        assertEquals("Title a0", first.title)
        assertEquals("Artist", first.artist)
        assertEquals("Album", first.album)
        assertEquals(123_000L, first.durationMs)
        assertEquals("FLAC", first.codec)
        assertEquals(24, first.bitDepth)
        assertEquals(96_000, first.sampleRateHz)
        assertTrue(first.tagsEnriched)

        val stream = first.streamUri.toHttpUrl()
        assertEquals("/rest/stream.view", stream.encodedPath)
        assertEquals("s-a0", stream.queryParameter("id"))
        val salt = stream.queryParameter("s")!!
        assertEquals(md5("p@ss$salt"), stream.queryParameter("t"))
        assertEquals("user", stream.queryParameter("u"))

        val cover = first.coverUri!!.toHttpUrl()
        assertEquals("/rest/getCoverArt.view", cover.encodedPath)
        assertEquals("cover-a0", cover.queryParameter("id"))
        assertEquals("1024", cover.queryParameter("size"))
    }

    @Test
    fun `syncLibrary stops on duplicate pages and skips albums without ids`() = runBlocking {
        val (duplicateClient, duplicateRequests) = newClient { request ->
            when (request.url.encodedPath) {
                "/rest/getAlbumList2.view" -> response(request, albumListJson((0 until 100).toList()))
                "/rest/getAlbum.view" -> response(request, albumDetailJson(request.url.queryParameter("id")!!))
                else -> response(request, "", code = 404)
            }
        }

        val duplicateTracks = duplicateClient.syncLibrary(source()) { _, _ -> }

        assertEquals(100, duplicateTracks.size)
        assertEquals(2, duplicateRequests.count { it.url.encodedPath == "/rest/getAlbumList2.view" })
        assertEquals(100, duplicateRequests.count { it.url.encodedPath == "/rest/getAlbum.view" })

        val (skipClient, skipRequests) = newClient { request ->
            when (request.url.encodedPath) {
                "/rest/getAlbumList2.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","albumList2":{"album":[{"id":null,"name":"Null id"},{"name":"Missing id"},{"id":"ok","name":null}]}}}"""
                )
                "/rest/getAlbum.view" -> response(request, albumDetailJson("ok"))
                else -> response(request, "", code = 404)
            }
        }
        val progress = mutableListOf<String>()

        val tracks = skipClient.syncLibrary(source()) { _, album -> progress += album }

        assertEquals(1, tracks.size)
        assertEquals(listOf("未知专辑"), progress)
        assertEquals(
            listOf("ok"),
            skipRequests.filter { it.url.encodedPath == "/rest/getAlbum.view" }
                .map { it.url.queryParameter("id") }
        )

        val (missingList, _) = newClient { request -> response(request, """{"subsonic-response":{"status":"ok"}}""") }
        assertTrue(missingList.syncLibrary(source()) { _, _ -> }.isEmpty())

        val (emptyPage, _) = newClient { request ->
            response(request, """{"subsonic-response":{"status":"ok","albumList2":{"album":[]}}}""")
        }
        assertTrue(emptyPage.syncLibrary(source()) { _, _ -> }.isEmpty())
    }

    @Test
    fun `syncLibrary fails on error status and skips failed album details`() = runBlocking {
        val (failed, _) = newClient { request ->
            response(
                request,
                """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}"""
            )
        }

        val error = runCatching { failed.syncLibrary(source()) { _, _ -> } }.exceptionOrNull()

        assertNotNull(error)
        assertEquals("Wrong username or password", error!!.message)

        val (detailFail, _) = newClient { request ->
            when (request.url.encodedPath) {
                "/rest/getAlbumList2.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","albumList2":{"album":[{"id":"bad","name":"Bad"},{"id":"good","name":"Good"}]}}}"""
                )
                "/rest/getAlbum.view" -> {
                    if (request.url.queryParameter("id") == "bad") {
                        response(
                            request,
                            """{"subsonic-response":{"status":"failed","error":{"code":70,"message":"Album not found"}}}"""
                        )
                    } else {
                        response(request, albumDetailJson("good"))
                    }
                }
                else -> response(request, "", code = 404)
            }
        }

        val tracks = detailFail.syncLibrary(source()) { _, _ -> }

        assertEquals(1, tracks.size)
        assertEquals("sub-1_sub_s-good", tracks.single().id)
    }

    @Test
    fun `syncLibrary skips albums with malformed truncated or missing detail payloads`() = runBlocking {
        val albumIds = listOf("good1", "badjson", "truncated", "missing", "http500", "good2")
        val albumsJson = albumIds.joinToString(",") { """{"id":"$it","name":"Album $it"}""" }
        val (client, _) = newClient { request ->
            when (request.url.encodedPath) {
                "/rest/getAlbumList2.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","albumList2":{"album":[$albumsJson]}}}"""
                )
                "/rest/getAlbum.view" -> when (request.url.queryParameter("id")) {
                    "good1" -> response(request, albumDetailJson("good1"))
                    "badjson" -> response(request, "not json")
                    "truncated" -> response(
                        request,
                        """{"subsonic-response":{"status":"ok","album":{"song":["""
                    )
                    "missing" -> response(
                        request,
                        """{"subsonic-response":{"status":"ok","album":{"name":"No Songs"}}}"""
                    )
                    "http500" -> response(request, "err", code = 500)
                    "good2" -> response(
                        request,
                        """{"subsonic-response":{"status":"ok","album":{"song":[42,{"id":"s-good2","title":"Title good2","artist":"Artist","album":"Album","duration":123,"suffix":"flac","bitDepth":24,"samplingRate":96000,"path":"Artist/Album/song.flac"}]}}}"""
                    )
                    else -> response(request, "", code = 404)
                }
                else -> response(request, "", code = 404)
            }
        }
        val logs = mutableListOf<String>()
        client.logWarning = { message, _ -> logs += message }

        val tracks = client.syncLibrary(source()) { _, _ -> }

        assertEquals(listOf("sub-1_sub_s-good1", "sub-1_sub_s-good2"), tracks.map { it.id })
        assertEquals(5, logs.size)
        assertTrue(logs.any { it.contains("badjson") })
        assertTrue(logs.any { it.contains("truncated") })
        assertTrue(logs.any { it.contains("missing") })
        assertTrue(logs.any { it.contains("http500") && it.contains("HTTP 500") })
        assertTrue(logs.any { it.contains("malformed song entry") })
    }

    @Test
    fun `syncLibrary maps explicit null and string fields safely`() = runBlocking {
        val (client, _) = newClient { request ->
            when (request.url.encodedPath) {
                "/rest/getAlbumList2.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","albumList2":{"album":[{"id":"a1","name":"A"}]}}}"""
                )
                "/rest/getAlbum.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","album":{"song":[{"id":"s1","title":null,"artist":null,"album":null,"path":null,"suffix":null,"coverArt":null,"duration":null,"bitDepth":null,"samplingRate":null},{"id":"s2","title":"T","artist":"Ar","album":"Al","path":"x/y.mp3","suffix":"mp3","coverArt":"c","duration":"125","bitDepth":"16","samplingRate":"44100"}]}}}"""
                )
                else -> response(request, "", code = 404)
            }
        }

        val tracks = client.syncLibrary(source()) { _, _ -> }

        assertEquals(2, tracks.size)
        val nulls = tracks.first { it.id == "sub-1_sub_s1" }
        assertEquals("/s1", nulls.filePath)
        assertEquals("/", nulls.parentFolder)
        assertEquals("未知曲目", nulls.title)
        assertEquals("未知艺术家", nulls.artist)
        assertEquals("未知专辑", nulls.album)
        assertEquals("FLAC", nulls.codec)
        assertEquals(16, nulls.bitDepth)
        assertEquals(44_100, nulls.sampleRateHz)
        assertEquals(0L, nulls.durationMs)
        assertNull(nulls.coverUri)

        val strings = tracks.first { it.title == "T" }
        assertEquals(125_000L, strings.durationMs)
        assertEquals("MP3", strings.codec)
        assertEquals(16, strings.bitDepth)
        assertEquals(44_100, strings.sampleRateHz)
        assertNotNull(strings.coverUri)
    }

    // endregion

    // region fetchLyrics

    @Test
    fun `fetchLyrics formats synced structured lines`() = runBlocking {
        val (client, requests) = newClient { request ->
            response(
                request,
                """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":0,"value":"Hello"},{"start":61234,"value":"World"},{"start":-1,"value":"bad"},{"start":1000,"value":"   "},{"start":3723004,"value":"End"}]}]}}}"""
            )
        }

        val lyrics = client.fetchLyrics(source(), "song-1", "Artist", "Title")

        assertEquals("[00:00.00]Hello\n[01:01.23]World\nbad\n[62:03.00]End", lyrics)
        val url = requests.single().url
        assertEquals("/rest/getLyricsBySongId.view", url.encodedPath)
        assertEquals("song-1", url.queryParameter("id"))
    }

    @Test
    fun `fetchLyrics falls back to classic lyrics when structured data is unavailable`() = runBlocking {
        val (unsyncedClient, _) = newClient { request ->
            response(
                request,
                """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[{"synced":false,"line":[{"start":0,"value":"Line A"},{"value":"Line B"}]}]}}}"""
            )
        }

        assertEquals("Line A\nLine B", unsyncedClient.fetchLyrics(source(), "s", "Artist", "Title"))

        val (fallbackClient, requests) = newClient { request ->
            when (request.url.encodedPath) {
                "/rest/getLyricsBySongId.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"failed","error":{"message":"no"}}}"""
                )
                "/rest/getLyrics.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","lyrics":{"value":"  Plain lyrics\n"}}}"""
                )
                else -> response(request, "", code = 404)
            }
        }

        val lyrics = fallbackClient.fetchLyrics(source(), "s", "", "Title")

        assertEquals("Plain lyrics", lyrics)
        assertEquals(2, requests.size)
        val classic = requests.last().url
        assertEquals("/rest/getLyrics.view", classic.encodedPath)
        assertEquals("Title", classic.queryParameter("title"))
        assertNull(classic.queryParameter("artist"))

        val (blankId, blankRequests) = newClient { request ->
            response(request, """{"subsonic-response":{"status":"ok","lyrics":{"value":"Only classic"}}}""")
        }
        assertEquals("Only classic", blankId.fetchLyrics(source(), "  ", "Artist", "Title"))
        assertEquals(listOf("/rest/getLyrics.view"), blankRequests.map { it.url.encodedPath })

        val (noTitle, noTitleRequests) = newClient { request -> response(request, "{}") }
        assertNull(noTitle.fetchLyrics(source(), "", "Artist", "   "))
        assertTrue(noTitleRequests.isEmpty())
    }

    @Test
    fun `fetchLyrics treats JSON null values as absent`() = runBlocking {
        val (client, _) = newClient { request ->
            when (request.url.encodedPath) {
                "/rest/getLyricsBySongId.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":0,"value":null}]}]}}}"""
                )
                "/rest/getLyrics.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","lyrics":{"value":null}}}"""
                )
                else -> response(request, "", code = 404)
            }
        }

        assertNull(client.fetchLyrics(source(), "s", "Artist", "Title"))
    }

    @Test
    fun `fetchLyrics returns null for malformed or failed responses`() = runBlocking {
        val (malformed, _) = newClient { request -> response(request, "not json") }
        assertNull(malformed.fetchLyrics(source(), "s", "Artist", "Title"))

        val (httpError, _) = newClient { request -> response(request, "", code = 500) }
        assertNull(httpError.fetchLyrics(source(), "s", "Artist", "Title"))

        val (empty, _) = newClient { request -> response(request, "") }
        assertNull(empty.fetchLyrics(source(), "s", "Artist", "Title"))
    }

    // endregion
}
