package com.auramusic.tv.core.data.scanner

import android.util.Log
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.db.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Subsonic / Navidrome OpenSubsonic API client (zero local scraping, incremental album sync).
 */
@Singleton
class SubsonicClient @Inject constructor(
    private val okHttpClient: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Warning sink for albums that are skipped during sync. The default logs through Android's
     * Log (wrapped so local JVM tests, where Log is a throwing stub, never break the sync).
     */
    internal var logWarning: (message: String, error: Throwable?) -> Unit = { message, error ->
        runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }

    private fun buildUrl(
        source: SourceEntity,
        endpoint: String,
        extraParams: Map<String, String> = emptyMap()
    ): String {
        val normalized = SourceUrlNormalizer.normalize(source)
        val base = normalized.host.trimEnd('/')
        val salt = UUID.randomUUID().toString().take(8)
        val token = md5("${normalized.password}$salt")
        val builder = "$base/rest/$endpoint.view".toHttpUrlOrNull()?.newBuilder()
            ?: throw IllegalArgumentException("无法识别的服务地址：$base（示例：192.168.5.145:14533）")
        builder.addQueryParameter("u", normalized.username)
        builder.addQueryParameter("t", token)
        builder.addQueryParameter("s", salt)
        builder.addQueryParameter("v", "1.16.1")
        builder.addQueryParameter("c", "AuraMusicTV")
        builder.addQueryParameter("f", "json")
        extraParams.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build().toString()
    }

    suspend fun ping(source: SourceEntity): Result<String> = withContext(Dispatchers.IO) {
        val normalized = SourceUrlNormalizer.normalize(source)
        val candidates = SourceUrlNormalizer.httpFallbackCandidates(source.host, normalized.host)
        var lastError: Throwable? = null

        for (candidateHost in candidates) {
            val attempt = runCatching {
                val url = buildUrl(normalized.copy(host = candidateHost), "ping")
                okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val body = resp.body?.string().orEmpty()
                    val root = parseEnvelope(body)
                    val status = root["status"]?.jsonPrimitive?.contentOrNull
                    if (status == "ok") {
                        "连接成功（${root["type"]?.jsonPrimitive?.contentOrNull ?: "Subsonic"} ${root["serverVersion"]?.jsonPrimitive?.contentOrNull.orEmpty()}）"
                    } else {
                        error(root.apiErrorMessage() ?: "用户名或密码错误")
                    }
                }
            }
            if (attempt.isSuccess) return@withContext attempt
            lastError = attempt.exceptionOrNull()
        }
        Result.failure(lastError ?: IllegalStateException("连接失败"))
    }

    suspend fun syncLibrary(
        source: SourceEntity,
        onProgress: (scanned: Int, currentAlbum: String) -> Unit
    ): List<TrackEntity> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<TrackEntity>()
        val seenAlbums = HashSet<String>()
        var offset = 0
        val pageSize = 100

        while (true) {
            val listUrl = buildUrl(
                source,
                "getAlbumList2",
                mapOf("type" to "alphabeticalByName", "size" to pageSize.toString(), "offset" to offset.toString())
            )
            val body = okHttpClient.newCall(Request.Builder().url(listUrl).build()).execute().use {
                if (!it.isSuccessful) error("Subsonic HTTP ${it.code}")
                it.body?.string().orEmpty()
            }
            val listRoot = parseEnvelope(body)
            if (listRoot.isFailedStatus()) error(listRoot.apiErrorMessage() ?: "Subsonic 请求失败")
            val albums = listRoot["albumList2"]?.jsonObject
                ?.get("album")?.jsonArray
                ?: break

            if (albums.isEmpty()) break

            val before = seenAlbums.size
            for (albumElem in albums) {
                val albumObj = albumElem.jsonObject
                val albumId = albumObj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                if (!seenAlbums.add(albumId)) continue
                val albumName = albumObj["name"]?.jsonPrimitive?.contentOrNull ?: "未知专辑"
                onProgress(tracks.size, albumName)

                val detailUrl = buildUrl(source, "getAlbum", mapOf("id" to albumId))
                val detailBody = okHttpClient.newCall(Request.Builder().url(detailUrl).build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        logWarning("Skipping album $albumId: HTTP ${resp.code}", null)
                        return@use null
                    }
                    resp.body?.string().orEmpty()
                } ?: continue
                // One malformed/truncated album detail must not abort the whole library sync.
                val detailRoot = try {
                    parseEnvelope(detailBody)
                } catch (e: Exception) {
                    logWarning("Skipping album $albumId: malformed getAlbum response", e)
                    continue
                }
                if (detailRoot.isFailedStatus()) {
                    logWarning(
                        "Skipping album $albumId: ${detailRoot.apiErrorMessage() ?: "request failed"}",
                        null
                    )
                    continue
                }
                val songs = detailRoot["album"]?.jsonObject
                    ?.get("song")?.jsonArray
                if (songs == null) {
                    logWarning("Skipping album $albumId: missing album.song", null)
                    continue
                }

                for (songElem in songs) {
                    val s = try {
                        songElem.jsonObject
                    } catch (e: Exception) {
                        logWarning("Skipping malformed song entry in album $albumId", e)
                        continue
                    }
                    val track = try {
                        mapSong(source, s)
                    } catch (e: Exception) {
                        logWarning("Skipping malformed song entry in album $albumId", e)
                        continue
                    }
                    tracks.add(track)
                }
            }

            if (albums.size < pageSize || seenAlbums.size == before) break
            offset += pageSize
        }

        tracks
    }

    internal fun songGain(song: JsonObject, kind: String): Float? {
        val nested = song["replayGain"] as? JsonObject
        val key = "REPLAYGAIN_${kind.uppercase()}_GAIN"
        val value = nested?.get("${kind}Gain") ?: song[key] ?: song[key.lowercase()]
        return AudioHeaderParser.gain((value as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull)
    }

    private fun mapSong(source: SourceEntity, song: JsonObject): TrackEntity {
        val songId = song["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val path = song["path"]?.jsonPrimitive?.contentOrNull ?: "/$songId"
        val parentFolder = path.substringBeforeLast("/", "/").ifBlank { "/" }
        val coverArtId = song["coverArt"]?.jsonPrimitive?.contentOrNull

        val streamUrl = buildUrl(source, "stream", mapOf("id" to songId))
        val coverUrl = coverArtId?.let { buildUrl(source, "getCoverArt", mapOf("id" to it, "size" to "1024")) }

        return TrackEntity(
            id = "${source.id}_sub_$songId",
            sourceId = source.id,
            sourceType = SourceType.SUBSONIC.name,
            filePath = path,
            parentFolder = parentFolder,
            streamUri = streamUrl,
            replayGainTrackDb = songGain(song, "track"),
            replayGainAlbumDb = songGain(song, "album"),
            title = song["title"]?.jsonPrimitive?.contentOrNull ?: "未知曲目",
            artist = song["artist"]?.jsonPrimitive?.contentOrNull ?: "未知艺术家",
            album = song["album"]?.jsonPrimitive?.contentOrNull ?: "未知专辑",
            durationMs = (song["duration"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L,
            coverUri = coverUrl,
            codec = song["suffix"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "FLAC",
            bitDepth = song["bitDepth"]?.jsonPrimitive?.intOrNull ?: 16,
            sampleRateHz = song["samplingRate"]?.jsonPrimitive?.intOrNull ?: 44100,
            tagsEnriched = true
        )
    }

    /**
     * Fetches synced or plain lyrics from Navidrome / OpenSubsonic:
     * 1) OpenSubsonic `getLyricsBySongId` (returns structured timed lines when available)
     * 2) Classic Subsonic `getLyrics` fallback by artist + title
     */
    suspend fun fetchLyrics(
        source: SourceEntity,
        songId: String,
        artist: String,
        title: String
    ): String? = withContext(Dispatchers.IO) {
        if (songId.isNotBlank()) {
            val structured = runCatching {
                val url = buildUrl(source, "getLyricsBySongId", mapOf("id" to songId))
                okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    val list = json.parseToJsonElement(body)
                        .jsonObject["subsonic-response"]?.jsonObject
                        ?.get("lyricsList")?.jsonObject
                        ?.get("structuredLyrics")?.jsonArray
                        ?: return@use null
                    val firstObj = list.firstOrNull()?.jsonObject ?: return@use null
                    val lines = firstObj["line"]?.jsonArray ?: return@use null
                    if (lines.isEmpty()) return@use null
                    val synced = firstObj["synced"]?.jsonPrimitive?.contentOrNull == "true"
                    val sb = StringBuilder()
                    for (lineElem in lines) {
                        val obj = lineElem.jsonObject
                        val text = obj["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (text.isEmpty()) continue
                        val startMs = obj["start"]?.jsonPrimitive?.longOrNull
                        if (synced && startMs != null && startMs >= 0L) {
                            val totalSec = startMs / 1000L
                            val min = totalSec / 60L
                            val sec = totalSec % 60L
                            val cs = (startMs % 1000L) / 10L
                            sb.append("[%02d:%02d.%02d]%s\n".format(min, sec, cs, text))
                        } else {
                            sb.append(text).append('\n')
                        }
                    }
                    sb.toString().trim().takeIf { it.isNotBlank() }
                }
            }.getOrNull()
            if (!structured.isNullOrBlank()) return@withContext structured
        }

        if (title.isBlank()) return@withContext null
        runCatching {
            val params = buildMap {
                if (artist.isNotBlank()) put("artist", artist)
                put("title", title)
            }
            val url = buildUrl(source, "getLyrics", params)
            okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                val lyricsObj = json.parseToJsonElement(body)
                    .jsonObject["subsonic-response"]?.jsonObject
                    ?.get("lyrics")?.jsonObject
                    ?: return@use null
                lyricsObj["value"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    /** Parses the standard Subsonic envelope; throws a readable error when the payload is not one. */
    private fun parseEnvelope(body: String): JsonObject =
        json.parseToJsonElement(body).jsonObject["subsonic-response"]?.jsonObject
            ?: error("响应不是有效的 Subsonic/Navidrome JSON")

    private fun JsonObject.isFailedStatus(): Boolean =
        this["status"]?.jsonPrimitive?.contentOrNull == "failed"

    private fun JsonObject.apiErrorMessage(): String? =
        this["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull

    private fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}

private const val TAG = "SubsonicClient"
