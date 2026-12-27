package com.auramusic.tv.core.data.scanner

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.provider.MediaStore
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.cache.CoverCacheManager
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.db.TrackEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val coverCacheManager: CoverCacheManager
) {
    private val supportedExtensions = setOf("flac", "wav", "mp3", "m4a", "aac", "ogg", "opus", "alac", "dsf", "dff", "ape")

    suspend fun scanDirectory(
        source: SourceEntity,
        onProgress: (scanned: Int, currentFile: String) -> Unit
    ): List<TrackEntity> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<TrackEntity>()
        val cues = CueIndex()
        val seenPaths = HashSet<String>()
        val covers = HashMap<File, String?>()
        fun coverFor(dir: File?): String? {
            if (dir == null) return null
            if (dir !in covers) covers[dir] = findAdjacentCover(dir)
            return covers[dir]
        }
        var count = 0

        if (source.host == AUTO_LOCAL_AND_USB) {
            // 1. Query Android MediaStore first (works reliably on Android 10–14 with READ_MEDIA_AUDIO
            //    across Music, Download, custom folders, and mounted USB drives).
            val mediaStoreTracks = queryMediaStoreAudio(source.id, ::coverFor) { fileName ->
                count++
                onProgress(count, fileName)
            }
            for ((canonicalPath, entity) in mediaStoreTracks) {
                if (seenPaths.add(canonicalPath)) {
                    tracks.addAll(cues.expand(File(canonicalPath), withGain(File(canonicalPath), entity)))
                }
            }

            // 2. Also walk standard local directories + all mounted USB volumes under /storage
            //    to pick up lossless formats (FLAC/DSF/APE) that MediaStore may not have indexed yet.
            val candidateRoots = discoverLocalAndUsbRoots()
            for (rootDir in candidateRoots) {
                scanFolderRecursive(source.id, rootDir, cues, seenPaths, ::coverFor) { fileName ->
                    count++
                    onProgress(count, fileName)
                }.forEach { tracks.add(it) }
            }
            return@withContext tracks
        }

        val rootDir = File(source.host)
        if (!rootDir.exists() || !rootDir.isDirectory) return@withContext emptyList()
        scanFolderRecursive(source.id, rootDir, cues, seenPaths, ::coverFor) { fileName ->
            count++
            onProgress(count, fileName)
        }
    }

    private val headerBuffer = ThreadLocal.withInitial { ByteArray(65536) }

    private fun withGain(file: File, row: TrackEntity): TrackEntity {
        if (!file.extension.equals("flac", true)) return row
        val bytes = headerBuffer.get() ?: return row
        val count = runCatching { file.inputStream().use { it.read(bytes) } }.getOrNull() ?: return row
        val header = AudioHeaderParser.parseFlacHeader(bytes, count)
        return row.copy(replayGainTrackDb = header.replayGainTrackDb, replayGainAlbumDb = header.replayGainAlbumDb)
    }

    private fun discoverLocalAndUsbRoots(): List<File> {
        val roots = linkedSetOf<File>()
        runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        }.getOrNull()?.takeIf { it.exists() && it.isDirectory }?.let { roots.add(it) }

        runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()?.takeIf { it.exists() && it.isDirectory }?.let { roots.add(it) }

        runCatching {
            val extRoot = Environment.getExternalStorageDirectory()
            listOf("音乐", "Audio", "Lossless", "FLAC").forEach { name ->
                val dir = File(extRoot, name)
                if (dir.exists() && dir.isDirectory) roots.add(dir)
            }
        }

        // Mounted USB drives on Android TV typically live at /storage/<UUID>
        runCatching {
            val storageDir = File("/storage")
            storageDir.listFiles()?.forEach { vol ->
                val n = vol.name.lowercase()
                if (vol.isDirectory && vol.canRead() && n != "emulated" && n != "self" && n != "enc_emulated") {
                    roots.add(vol)
                }
            }
        }
        return roots.toList()
    }

    private suspend fun scanFolderRecursive(
        sourceId: String,
        rootDir: File,
        cues: CueIndex,
        seenPaths: MutableSet<String>,
        coverFor: (File?) -> String?,
        onFileFound: (String) -> Unit
    ): List<TrackEntity> {
        val list = mutableListOf<TrackEntity>()
        rootDir.walkTopDown()
            .maxDepth(8)
            .onEnter { dir ->
                val name = dir.name
                !name.startsWith(".") && name != "Android" && name != "LOST.DIR" && dir.canRead()
            }
            .filter { file -> file.isFile && file.extension.lowercase() in supportedExtensions }
            .forEach { file ->
                val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                if (seenPaths.add(key)) {
                    onFileFound(file.name)
                    val row = parseLocalAudioFile(sourceId, rootDir, file, coverFor(file.parentFile))
                    list.addAll(cues.expand(file, withGain(file, row)))
                }
            }
        return list
    }

    private fun queryMediaStoreAudio(
        sourceId: String,
        coverFor: (File?) -> String?,
        onFileFound: (String) -> Unit
    ): List<Pair<String, TrackEntity>> {
        val result = mutableListOf<Pair<String, TrackEntity>>()
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                "${MediaStore.Audio.Media.DURATION} > 5000",
                null,
                "${MediaStore.Audio.Media.ALBUM} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)

                while (cursor.moveToNext()) {
                    val mediaId = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(uri, mediaId).toString()
                    val filePath = if (dataCol >= 0) cursor.getString(dataCol).orEmpty() else ""
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                    val file = if (filePath.isNotBlank()) File(filePath) else null
                    val ext = (file?.extension?.ifBlank { null } ?: displayName.substringAfterLast('.', "mp3")).lowercase()
                    if (ext !in supportedExtensions) continue

                    val canonicalKey = file?.let { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) } ?: contentUri
                    val parentFolder = file?.parentFile?.absolutePath
                        ?.removePrefix("/storage/emulated/0")
                        ?.trimStart('/')
                        ?.ifBlank { "本机音乐" } ?: "本机音乐"
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() }
                        ?: file?.nameWithoutExtension ?: displayName.substringBeforeLast('.')
                    val artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "未知艺术家"
                    val album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: parentFolder.substringAfterLast('/')
                    val durationMs = cursor.getLong(durCol).coerceAtLeast(0L)
                    val adjacentCover = coverFor(file?.parentFile)
                    val lrcFile = file?.let { File(it.parentFile, "${it.nameWithoutExtension}.lrc") }
                    val lyricUri = if (lrcFile != null && lrcFile.exists() && lrcFile.isFile) lrcFile.toURI().toString() else null

                    onFileFound(displayName.ifBlank { title })
                    result.add(
                        canonicalKey to TrackEntity(
                            id = "${sourceId}_ms_$mediaId",
                            sourceId = sourceId,
                            sourceType = SourceType.LOCAL.name,
                            filePath = filePath.ifBlank { displayName },
                            parentFolder = parentFolder,
                            streamUri = contentUri,
                            title = title,
                            artist = artist,
                            album = album,
                            durationMs = durationMs,
                            coverUri = adjacentCover,
                            lyricUri = lyricUri,
                            codec = ext.uppercase(),
                            bitDepth = if (ext == "flac" || ext == "wav") 24 else 16,
                            sampleRateHz = 44100,
                            tagsEnriched = true
                        )
                    )
                }
            }
        }
        return result
    }

    private suspend fun parseLocalAudioFile(
        sourceId: String,
        rootDir: File,
        file: File,
        adjacentCover: String?
    ): TrackEntity {
        val relativePath = runCatching { file.relativeTo(rootDir).path.replace("\\", "/") }
            .getOrDefault(file.name)
        val rootPrefix = rootDir.name.ifBlank { "本地" }
        val relParent = runCatching { file.parentFile?.relativeTo(rootDir)?.path?.replace("\\", "/").orEmpty() }
            .getOrDefault("")
        val parentFolder = if (relParent.isBlank()) rootPrefix else "$rootPrefix/$relParent"

        var title = file.nameWithoutExtension
        var artist = "未知艺术家"
        var album = file.parentFile?.name ?: "未知专辑"
        var durationMs = 0L
        var sampleRate = 44100
        var bitDepth = if (file.extension.equals("flac", true) || file.extension.equals("wav", true)) 24 else 16
        var coverUri = adjacentCover

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }?.let { title = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }?.let { artist = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.takeIf { it.isNotBlank() }?.let { album = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.let { durationMs = it }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                    ?.toIntOrNull()?.let { sampleRate = it }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)
                    ?.toIntOrNull()?.let { if (it > 0) bitDepth = it }
            }

            if (coverUri == null) {
                val artBytes = retriever.embeddedPicture
                if (artBytes != null && artBytes.isNotEmpty()) {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, options)
                    options.inJustDecodeBounds = false
                    options.inSampleSize = 1
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize >=
                        CoverCacheManager.LIST_THUMB_PX * 2) {
                        options.inSampleSize *= 2
                    }
                    val bmp = BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, options)
                    if (bmp != null) {
                        try {
                            coverUri = coverCacheManager.saveCompressedCover(
                                key = "$sourceId:$album:$artist",
                                source = bmp,
                                isPlayerFullRes = false
                            )
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Fallback gracefully to filename-derived metadata
        } finally {
            runCatching { retriever.release() }
        }

        val lrcFile = File(file.parentFile, "${file.nameWithoutExtension}.lrc")
        val lyricUri = if (lrcFile.exists() && lrcFile.isFile) lrcFile.toURI().toString() else null

        return TrackEntity(
            id = "${sourceId}_${file.absolutePath.hashCode()}",
            sourceId = sourceId,
            sourceType = SourceType.LOCAL.name,
            filePath = relativePath,
            parentFolder = parentFolder,
            streamUri = file.toURI().toString(),
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            coverUri = coverUri,
            lyricUri = lyricUri,
            codec = file.extension.uppercase(),
            bitDepth = bitDepth,
            sampleRateHz = sampleRate,
            tagsEnriched = true
        )
    }

    private fun findAdjacentCover(dir: File?): String? {
        if (dir == null) return null
        val candidates = listOf("cover.jpg", "cover.png", "folder.jpg", "album.jpg", "front.jpg")
        return candidates
            .map { File(dir, it) }
            .firstOrNull { it.exists() && it.isFile }
            ?.toURI()
            ?.toString()
    }

    companion object {
        const val AUTO_LOCAL_AND_USB = "AUTO_LOCAL_AND_USB"
    }
}

/**
 * BroadcastReceiver for USB hot-plug events (MEDIA_MOUNTED / MEDIA_EJECT / MEDIA_UNMOUNTED).
 */
class UsbMountReceiver(
    private val onMounted: (path: String) -> Unit,
    private val onUnmounted: (path: String) -> Unit
) : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        val path = intent.data?.path ?: return
        when (action) {
            Intent.ACTION_MEDIA_MOUNTED -> onMounted(path)
            Intent.ACTION_MEDIA_EJECT,
            Intent.ACTION_MEDIA_UNMOUNTED,
            Intent.ACTION_MEDIA_REMOVED -> onUnmounted(path)
        }
    }
}
