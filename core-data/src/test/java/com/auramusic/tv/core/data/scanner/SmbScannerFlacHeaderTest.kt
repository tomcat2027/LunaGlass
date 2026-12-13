package com.auramusic.tv.core.data.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Unit tests for [SmbScanner]'s FLAC header parsing (delegated to [AudioHeaderParser]):
 * STREAMINFO sample-rate / bit-depth / duration decoding and VORBIS_COMMENT tag extraction from a
 * 64KB Range Read buffer. These run on the JVM without touching SMB or Android APIs.
 */
class SmbScannerFlacHeaderTest {

    private val scanner = SmbScanner()

    // region synthetic FLAC builders

    private fun leInt(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte()
    )

    private fun metadataBlockHeader(type: Int, length: Int, isLast: Boolean): ByteArray = byteArrayOf(
        ((if (isLast) 0x80 else 0x00) or (type and 0x7F)).toByte(),
        ((length ushr 16) and 0xFF).toByte(),
        ((length ushr 8) and 0xFF).toByte(),
        (length and 0xFF).toByte()
    )

    private fun streamInfoBlock(sampleRate: Int, bitDepth: Int, totalSamples: Long): ByteArray {
        val payload = ByteArray(34)
        // min/max block size (4096) and min/max frame size (0)
        payload[0] = 0x10
        payload[1] = 0x00
        payload[2] = 0x10
        payload[3] = 0x00
        // 20-bit sample rate, 3-bit (channels - 1), 5-bit (bit depth - 1), 36-bit total samples
        payload[10] = ((sampleRate ushr 12) and 0xFF).toByte()
        payload[11] = ((sampleRate ushr 4) and 0xFF).toByte()
        payload[12] = (((sampleRate and 0x0F) shl 4) or (1 shl 1)).toByte() // 2 channels
        val bitDepthMinusOne = bitDepth - 1
        payload[12] = (payload[12].toInt() or ((bitDepthMinusOne ushr 4) and 0x01)).toByte()
        payload[13] = (((bitDepthMinusOne and 0x0F) shl 4) or
            ((totalSamples ushr 32) and 0x0F).toInt()).toByte()
        payload[14] = ((totalSamples ushr 24) and 0xFF).toByte()
        payload[15] = ((totalSamples ushr 16) and 0xFF).toByte()
        payload[16] = ((totalSamples ushr 8) and 0xFF).toByte()
        payload[17] = (totalSamples and 0xFF).toByte()
        return payload
    }

    private fun vorbisCommentBlock(tags: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        val vendor = "AuraMusic".toByteArray(Charsets.UTF_8)
        out.write(leInt(vendor.size))
        out.write(vendor)
        out.write(leInt(tags.size))
        tags.forEach { (key, value) ->
            val entry = "$key=$value".toByteArray(Charsets.UTF_8)
            out.write(leInt(entry.size))
            out.write(entry)
        }
        return out.toByteArray()
    }

    private fun buildFlac(
        sampleRate: Int = 96_000,
        bitDepth: Int = 24,
        totalSamples: Long = 96_000L * 214,
        tags: Map<String, String> = mapOf(
            "TITLE" to "Midnight Vinyl (4K Demo)",
            "ARTIST" to "Aura Acoustic Quartet",
            "ALBUM" to "Living Room Sessions Vol. 1"
        )
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        val streamInfo = streamInfoBlock(sampleRate, bitDepth, totalSamples)
        out.write(metadataBlockHeader(type = 0, length = streamInfo.size, isLast = false))
        out.write(streamInfo)
        if (tags.isNotEmpty()) {
            val vorbis = vorbisCommentBlock(tags)
            out.write(metadataBlockHeader(type = 4, length = vorbis.size, isLast = true))
            out.write(vorbis)
        }
        return out.toByteArray()
    }

    // endregion

    @Test
    fun `parses streaminfo sample rate bit depth and duration`() {
        val header = buildFlac(sampleRate = 96_000, bitDepth = 24, totalSamples = 96_000L * 214)

        val meta = scanner.parseFlacHeaderBytes(header)

        assertEquals(96_000, meta.sampleRateHz)
        assertEquals(24, meta.bitDepth)
        assertEquals(214_000L, meta.durationMs)
    }

    @Test
    fun `parses vorbis comment title artist and album`() {
        val header = buildFlac()

        val meta = scanner.parseFlacHeaderBytes(header)

        assertEquals("Midnight Vinyl (4K Demo)", meta.title)
        assertEquals("Aura Acoustic Quartet", meta.artist)
        assertEquals("Living Room Sessions Vol. 1", meta.album)
        assertTrue(meta.hasUsefulTags)
    }

    @Test
    fun `parses 44_1khz 16bit flac`() {
        val header = buildFlac(sampleRate = 44_100, bitDepth = 16, totalSamples = 44_100L * 226)

        val meta = scanner.parseFlacHeaderBytes(header)

        assertEquals(44_100, meta.sampleRateHz)
        assertEquals(16, meta.bitDepth)
        assertEquals(226_000L, meta.durationMs)
    }

    @Test
    fun `truncated header still yields streaminfo duration without crashing`() {
        val full = buildFlac()
        // Cut inside the VORBIS_COMMENT payload: only STREAMINFO survives the 64KB Range Read.
        val truncated = full.copyOf(4 + 4 + 34)

        val meta = scanner.parseFlacHeaderBytes(truncated)

        assertEquals(96_000, meta.sampleRateHz)
        assertEquals(24, meta.bitDepth)
        assertEquals(214_000L, meta.durationMs)
        assertNull(meta.title)
        assertTrue(meta.hasUsefulTags) // duration alone is useful metadata
    }

    @Test
    fun `handles non flac and empty buffers gracefully`() {
        assertFalse(scanner.parseFlacHeaderBytes(ByteArray(0)).hasUsefulTags)
        assertFalse(scanner.parseFlacHeaderBytes(byteArrayOf(0x49, 0x44, 0x33)).hasUsefulTags)

        val fallback = AudioHeaderParser.parseHeader(byteArrayOf(1, 2, 3, 4, 5), 5, "wav")
        assertEquals(24, fallback.bitDepth)
        assertFalse(fallback.hasUsefulTags)
    }

    @Test
    fun `shared parser matches smb scanner delegation`() {
        val header = buildFlac(tags = mapOf("TITLE" to "Emerald Tide", "ALBUM" to "Fjord & Horizon"))

        val viaScanner = scanner.parseFlacHeaderBytes(header)
        val viaParser = AudioHeaderParser.parseHeader(header, header.size, "FLAC")

        assertEquals(viaScanner.title, viaParser.title)
        assertEquals(viaScanner.album, viaParser.album)
        assertEquals(viaScanner.durationMs, viaParser.durationMs)
        assertEquals("Emerald Tide", viaParser.title)
    }
}
