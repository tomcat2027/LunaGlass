package com.auramusic.tv.core.data.scanner

import android.net.Uri
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.db.TrackEntity
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.protocol.commons.EnumWithValue
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.EnumSet
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SMB2/3 library scanner using Range Read (first 64KB header only) to parse FLAC Vorbis comments
 * and basic ID3v2 tags without ever downloading full lossless audio files.
 */
@Singleton
class SmbScanner @Inject constructor() {

    private val audioExtensions = setOf("flac", "wav", "mp3", "m4a", "aac", "ogg", "alac")

    suspend fun testConnection(source: SourceEntity): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            SMBClient().use { client ->
                val conn = if (source.port != null) client.connect(source.host, source.port) else client.connect(source.host)
                conn.use { c ->
                    val auth = if (source.username.isBlank()) {
                        AuthenticationContext.guest()
                    } else {
                        AuthenticationContext(source.username, source.password.toCharArray(), source.domain)
                    }
                    val session = c.authenticate(auth)
                    session.use { s ->
                        val shareName = source.shareOrRootPath.trim('/').substringBefore('/')
                        val rawShare = s.connectShare(shareName)
                        rawShare.use {
                            if (it !is DiskShare) error("无法挂载共享目录: $shareName")
                            "SMB 连接成功（共享目录: $shareName）"
                        }
                    }
                }
            }
        }
    }

    suspend fun scan(
        source: SourceEntity,
        onProgress: (scanned: Int, currentFile: String) -> Unit
    ): List<TrackEntity> = withContext(Dispatchers.IO) {
        val sharePathParts = source.shareOrRootPath.trim('/').split('/', limit = 2)
        val shareName = sharePathParts.firstOrNull().orEmpty()
        val subRoot = sharePathParts.getOrNull(1).orEmpty().replace("/", "\\")
        if (shareName.isBlank()) return@withContext emptyList()

        val tracks = mutableListOf<TrackEntity>()
        SMBClient().use { client ->
            val conn = if (source.port != null) client.connect(source.host, source.port) else client.connect(source.host)

            conn.use { c ->
                val auth = if (source.username.isBlank()) {
                    AuthenticationContext.guest()
                } else {
                    AuthenticationContext(source.username, source.password.toCharArray(), source.domain)
                }
                c.authenticate(auth).use { session ->
                    val rawShare = session.connectShare(shareName)
                    rawShare.use { share ->
                        val diskShare = share as? DiskShare ?: return@withContext emptyList()
                        walkSmbFolder(
                            source = source,
                            share = diskShare,
                            shareName = shareName,
                            dirPath = subRoot,
                            tracks = tracks,
                            onProgress = onProgress
                        )
                    }
                }
            }
        }
        tracks
    }

    private fun walkSmbFolder(
        source: SourceEntity,
        share: DiskShare,
        shareName: String,
        dirPath: String,
        tracks: MutableList<TrackEntity>,
        onProgress: (Int, String) -> Unit
    ) {
        val entries = runCatching { share.list(dirPath) }.getOrNull() ?: return
        for (entry in entries) {
            val name = entry.fileName
            if (name == "." || name == ".." || name.startsWith(".")) continue

            val childSmbPath = if (dirPath.isBlank()) name else "$dirPath\\$name"
            val isDir = EnumWithValue.EnumUtils.isSet(
                entry.fileAttributes,
                FileAttributes.FILE_ATTRIBUTE_DIRECTORY
            )

            if (isDir) {
                walkSmbFolder(source, share, shareName, childSmbPath, tracks, onProgress)
            } else {
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext in audioExtensions) {
                    val normalizedPath = childSmbPath.replace("\\", "/")
                    onProgress(tracks.size + 1, name)
                    val headerMeta = readHeaderRangeMetadata(share, childSmbPath, ext)
                    val encodedSegments = normalizedPath.split("/").joinToString("/") { Uri.encode(it) }
                    val streamUri = "smb://${source.id}/${Uri.encode(shareName)}/$encodedSegments"

                    tracks.add(
                        TrackEntity(
                            id = "${source.id}_${normalizedPath.hashCode()}",
                            sourceId = source.id,
                            sourceType = SourceType.SMB.name,
                            filePath = normalizedPath,
                            parentFolder = normalizedPath.substringBeforeLast("/", "/"),
                            streamUri = streamUri,
                            replayGainTrackDb = headerMeta.replayGainTrackDb,
                            replayGainAlbumDb = headerMeta.replayGainAlbumDb,
                            title = headerMeta.title ?: name.substringBeforeLast('.'),
                            artist = headerMeta.artist ?: "未知艺术家",
                            album = headerMeta.album ?: normalizedPath.substringBeforeLast("/", "未知专辑")
                                .substringAfterLast("/"),
                            durationMs = headerMeta.durationMs,
                            codec = ext.uppercase(),
                            bitDepth = headerMeta.bitDepth,
                            sampleRateHz = headerMeta.sampleRateHz,
                            tagsEnriched = true
                        )
                    )
                }
            }
        }
    }

    /**
     * Delegates to the shared [AudioHeaderParser] so SMB Range Read and WebDAV HTTP Range scraping
     * share one code path (and one unit-testable FLAC header parser).
     */
    internal fun parseFlacHeaderBytes(
        data: ByteArray,
        length: Int = data.size
    ): AudioHeaderParser.HeaderMeta = AudioHeaderParser.parseFlacHeader(data, length)

    /**
     * Strictly reads at most 64KB from the beginning of the SMB file (Range Read).
     * Parses FLAC STREAMINFO + VORBIS_COMMENT blocks directly in memory.
     */
    private fun readHeaderRangeMetadata(share: DiskShare, smbPath: String, ext: String): AudioHeaderParser.HeaderMeta {
        return runCatching {
            val file = share.openFile(
                smbPath,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            )
            file.use { f ->
                val buf = ByteArray(65_536)
                val read = f.read(buf, 0L, 0, buf.size)
                if (read <= 12) return AudioHeaderParser.HeaderMeta()
                AudioHeaderParser.parseHeader(buf, read, ext)
            }
        }.getOrDefault(AudioHeaderParser.HeaderMeta())
    }
}
