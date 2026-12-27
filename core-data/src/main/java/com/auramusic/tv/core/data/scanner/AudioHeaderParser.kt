package com.auramusic.tv.core.data.scanner

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Shared, dependency-free audio header parser used by the staged scrapers:
 * - [SmbScanner] (SMB Range Read, first 64KB)
 * - [WebDavScanner] (HTTP Range GET, first 64KB)
 *
 * Pure JVM Kotlin (no Android framework calls) so it stays unit-testable in `testDebugUnitTest`.
 */
object AudioHeaderParser {

    internal fun gain(value: String?): Float? = value?.trim()?.lowercase()
        ?.removeSuffix("db")?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }

    data class HeaderMeta(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val durationMs: Long = 0L,
        val sampleRateHz: Int = 44100,
        val bitDepth: Int = 16,
        val replayGainTrackDb: Float? = null,
        val replayGainAlbumDb: Float? = null
    ) {
        val hasUsefulTags: Boolean
            get() = !title.isNullOrBlank() || !artist.isNullOrBlank() || !album.isNullOrBlank() || durationMs > 0L ||
                replayGainTrackDb != null || replayGainAlbumDb != null
    }

    /**
     * Parses whatever header metadata could be recovered from the first [length] bytes of [data].
     * FLAC is fully supported (STREAMINFO + VORBIS_COMMENT); other codecs fall back to sane defaults.
     */
    fun parseHeader(data: ByteArray, length: Int, ext: String): HeaderMeta {
        val safeLength = length.coerceIn(0, data.size)
        val normalizedExt = ext.lowercase()
        if (safeLength >= 4 && normalizedExt == "flac" && isFlacMagic(data)) {
            return parseFlacHeader(data, safeLength)
        }
        return HeaderMeta(bitDepth = if (normalizedExt == "wav") 24 else 16)
    }

    fun isFlacMagic(data: ByteArray): Boolean =
        data.size >= 4 &&
            data[0] == 'f'.code.toByte() &&
            data[1] == 'L'.code.toByte() &&
            data[2] == 'a'.code.toByte() &&
            data[3] == 'C'.code.toByte()

    /**
     * Parses FLAC metadata blocks: STREAMINFO (type 0) for sample rate / bit depth / duration and
     * VORBIS_COMMENT (type 4) for TITLE / ARTIST / ALBUM tags.
     */
    fun parseFlacHeader(data: ByteArray, length: Int): HeaderMeta {
        // Public API: callers may pass a read length larger than the buffer (or a negative one).
        // Clamp once so every subsequent block/comment bound check is relative to real bytes.
        val safeLength = length.coerceIn(0, data.size)
        if (safeLength < 8 || !isFlacMagic(data)) return HeaderMeta()
        var pos = 4
        var sampleRate = 44100
        var bitDepth = 16
        var durationMs = 0L
        var trackGain: Float? = null
        var albumGain: Float? = null
        var title: String? = null
        var artist: String? = null
        var album: String? = null

        while (pos + 4 <= safeLength) {
            val header = data[pos].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val blockType = header and 0x7F
            val blockLen = ((data[pos + 1].toInt() and 0xFF) shl 16) or
                ((data[pos + 2].toInt() and 0xFF) shl 8) or
                (data[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + blockLen > safeLength) break

            when (blockType) {
                0 -> if (blockLen >= 18) { // STREAMINFO
                    val b10 = data[pos + 10].toInt() and 0xFF
                    val b11 = data[pos + 11].toInt() and 0xFF
                    val b12 = data[pos + 12].toInt() and 0xFF
                    val b13 = data[pos + 13].toInt() and 0xFF
                    sampleRate = (b10 shl 12) or (b11 shl 4) or (b12 ushr 4)
                    bitDepth = (((b12 and 0x01) shl 4) or (b13 ushr 4)) + 1
                    val totalSamples = ((b13 and 0x0F).toLong() shl 32) or
                        ((data[pos + 14].toLong() and 0xFF) shl 24) or
                        ((data[pos + 15].toLong() and 0xFF) shl 16) or
                        ((data[pos + 16].toLong() and 0xFF) shl 8) or
                        (data[pos + 17].toLong() and 0xFF)
                    if (sampleRate > 0) durationMs = (totalSamples * 1000L) / sampleRate
                }

                4 -> { // VORBIS_COMMENT (little-endian lengths)
                    val bb = ByteBuffer.wrap(data, pos, blockLen).order(ByteOrder.LITTLE_ENDIAN)
                    if (bb.remaining() >= 8) {
                        val vendorLen = bb.int
                        if (vendorLen in 0..bb.remaining()) {
                            bb.position(bb.position() + vendorLen)
                            if (bb.remaining() >= 4) {
                                val commentCount = bb.int
                                repeat(commentCount.coerceIn(0, 64)) {
                                    if (bb.remaining() < 4) return@repeat
                                    val len = bb.int
                                    if (len < 0 || len > bb.remaining()) return@repeat
                                    val bytes = ByteArray(len)
                                    bb.get(bytes)
                                    val kv = String(bytes, Charsets.UTF_8)
                                    val idx = kv.indexOf('=')
                                    if (idx > 0) {
                                        val key = kv.substring(0, idx).uppercase()
                                        val value = kv.substring(idx + 1).trim()
                                        if (value.isNotEmpty()) {
                                            when (key) {
                                                "REPLAYGAIN_TRACK_GAIN" -> trackGain = gain(value)
                                                "REPLAYGAIN_ALBUM_GAIN" -> albumGain = gain(value)
                                                "TITLE" -> title = value
                                                "ARTIST" -> artist = value
                                                "ALBUM" -> album = value
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            pos += blockLen
            if (isLast) break
        }

        return HeaderMeta(
            replayGainTrackDb = trackGain,
            replayGainAlbumDb = albumGain,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            sampleRateHz = sampleRate,
            bitDepth = bitDepth
        )
    }
}
