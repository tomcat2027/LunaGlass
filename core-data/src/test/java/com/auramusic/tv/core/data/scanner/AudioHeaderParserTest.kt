package com.auramusic.tv.core.data.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Pure-JVM edge-case tests for [AudioHeaderParser]. Complements
 * [SmbScannerFlacHeaderTest] by driving malformed/truncated metadata blocks directly.
 */
class AudioHeaderParserTest {

    // region synthetic FLAC builders

    private fun leInt(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte()
    )

    private fun blockHeader(type: Int, length: Int, isLast: Boolean): ByteArray = byteArrayOf(
        ((if (isLast) 0x80 else 0x00) or (type and 0x7F)).toByte(),
        ((length ushr 16) and 0xFF).toByte(),
        ((length ushr 8) and 0xFF).toByte(),
        (length and 0xFF).toByte()
    )

    private fun streamInfoPayload(sampleRate: Int, bitDepth: Int, totalSamples: Long): ByteArray {
        val payload = ByteArray(34)
        payload[10] = ((sampleRate ushr 12) and 0xFF).toByte()
        payload[11] = ((sampleRate ushr 4) and 0xFF).toByte()
        payload[12] = (((sampleRate and 0x0F) shl 4) or (1 shl 1)).toByte()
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

    private fun vorbisPayload(comments: List<String>, vendor: String = "AuraMusic"): ByteArray {
        val out = ByteArrayOutputStream()
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        out.write(leInt(vendorBytes.size))
        out.write(vendorBytes)
        out.write(leInt(comments.size))
        comments.forEach { entry ->
            val bytes = entry.toByteArray(Charsets.UTF_8)
            out.write(leInt(bytes.size))
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun block(type: Int, payload: ByteArray, isLast: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(blockHeader(type, payload.size, isLast))
        out.write(payload)
        return out.toByteArray()
    }

    private fun flacWithStreamInfo(
        sampleRate: Int = 44_100,
        bitDepth: Int = 16,
        totalSamples: Long = 44_100L,
        tags: List<String>? = null,
        streamInfoLast: Boolean = tags == null
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(block(0, streamInfoPayload(sampleRate, bitDepth, totalSamples), streamInfoLast))
        if (tags != null) {
            out.write(block(4, vorbisPayload(tags), isLast = true))
        }
        return out.toByteArray()
    }

    // endregion

    @Test
    fun `parseHeader clamps length to buffer bounds`() {
        val data = flacWithStreamInfo(sampleRate = 48_000, bitDepth = 24, totalSamples = 48_000L)

        val exact = AudioHeaderParser.parseHeader(data, data.size, "flac")
        val oversized = AudioHeaderParser.parseHeader(data, data.size + 10_000, "flac")
        val negative = AudioHeaderParser.parseHeader(data, -1, "flac")

        assertEquals(48_000, exact.sampleRateHz)
        assertEquals(exact, oversized)
        assertFalse(negative.hasUsefulTags)
    }

    @Test
    fun `parseFlacHeader clamps oversized length to buffer bounds`() {
        // STREAMINFO declares its full 34-byte payload but the buffer is cut short. Callers that
        // pass a read length larger than the buffer must not make the parser index past the array.
        val data = flacWithStreamInfo(sampleRate = 96_000, bitDepth = 24, totalSamples = 96_000L)
        val truncated = data.copyOf(4 + 4 + 12)

        val meta = AudioHeaderParser.parseFlacHeader(truncated, truncated.size + 128)

        assertEquals(44_100, meta.sampleRateHz)
        assertEquals(16, meta.bitDepth)
        assertEquals(0L, meta.durationMs)
    }

    @Test
    fun `parseFlacHeader returns defaults for short or foreign buffers`() {
        assertEquals(AudioHeaderParser.HeaderMeta(), AudioHeaderParser.parseFlacHeader(ByteArray(0), 0))
        assertEquals(
            AudioHeaderParser.HeaderMeta(),
            AudioHeaderParser.parseFlacHeader("fLaC".toByteArray(), 4)
        )
        assertEquals(
            AudioHeaderParser.HeaderMeta(),
            AudioHeaderParser.parseFlacHeader("ID3\u0004not-flac".toByteArray(), 12)
        )
        assertEquals(
            AudioHeaderParser.HeaderMeta(),
            AudioHeaderParser.parseFlacHeader(flacWithStreamInfo(), Int.MIN_VALUE)
        )
    }

    @Test
    fun `parses UTF-8 tags and keeps equals signs inside values`() {
        val header = flacWithStreamInfo(
            tags = listOf(
                "title=夜曲 = Moonlight",
                "artist=露娜 乐团",
                "album=第一张 · Live"
            )
        )

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertEquals("夜曲 = Moonlight", meta.title)
        assertEquals("露娜 乐团", meta.artist)
        assertEquals("第一张 · Live", meta.album)
        assertTrue(meta.hasUsefulTags)
    }

    @Test
    fun `vorbis keys are case insensitive and values are trimmed`() {
        val header = flacWithStreamInfo(
            tags = listOf(
                "title=  Spaced Title  ",
                "ArTiSt=Case Artist",
                "album=   ",
                "comment=ignored",
                "no-equals-sign"
            )
        )

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertEquals("Spaced Title", meta.title)
        assertEquals("Case Artist", meta.artist)
        assertNull(meta.album)
    }

    @Test
    fun `duplicate tags use the last value`() {
        val header = flacWithStreamInfo(
            tags = listOf("TITLE=First", "TITLE=Second", "ARTIST=Only")
        )

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertEquals("Second", meta.title)
        assertEquals("Only", meta.artist)
    }

    @Test
    fun `malformed vorbis lengths do not crash or invent tags`() {
        // vendor length negative
        val negativeVendor = leInt(-1) + leInt(1) + leInt(9) + "TITLE=bad".toByteArray()
        // vendor length larger than remaining block
        val oversizedVendor = leInt(10_000) + "Aura".toByteArray()
        // vendor consumes entire block (no room for comment count)
        val vendorEatsBlock = leInt(8) + "12345678".toByteArray()
        // negative comment count
        val negativeCount = leInt(0) + leInt(-3)
        // comment length negative
        val negativeCommentLength = leInt(0) + leInt(1) + leInt(-7)
        // comment length larger than remaining block
        val oversizedCommentLength = leInt(0) + leInt(1) + leInt(Int.MAX_VALUE) + "TITLE=x".toByteArray()
        // zero-length comment entry
        val zeroLengthComment = leInt(0) + leInt(1) + leInt(0)
        // truncated comment count
        val truncatedCount = leInt(0) + byteArrayOf(1, 2)

        val malformed = listOf(
            negativeVendor, oversizedVendor, vendorEatsBlock, negativeCount,
            negativeCommentLength, oversizedCommentLength, zeroLengthComment, truncatedCount
        )

        malformed.forEachIndexed { index, payload ->
            val out = ByteArrayOutputStream()
            out.write("fLaC".toByteArray(Charsets.US_ASCII))
            out.write(block(0, streamInfoPayload(48_000, 24, 48_000L), isLast = false))
            out.write(block(4, payload, isLast = true))
            val header = out.toByteArray()

            val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

            assertEquals("payload #$index sample rate", 48_000, meta.sampleRateHz)
            assertNull("payload #$index title", meta.title)
            assertNull("payload #$index artist", meta.artist)
            assertNull("payload #$index album", meta.album)
        }
    }

    @Test
    fun `malformed comment length stops later valid tags from being read as garbage`() {
        // First comment claims a huge length; the remaining bytes actually contain another valid
        // "TITLE=..." entry. The parser must not reinterpret that entry as a length prefix.
        val payload = leInt(0) + leInt(2) +
            leInt(Int.MAX_VALUE) + "TITLE=should-not-be-read".toByteArray() +
            leInt(5) + "ALBUM".toByteArray()
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(block(0, streamInfoPayload(44_100, 16, 44_100L), isLast = false))
        out.write(block(4, payload, isLast = true))
        val header = out.toByteArray()

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertNull(meta.title)
        assertNull(meta.album)
    }

    @Test
    fun `comment count is capped at 64 entries`() {
        val comments = (1..70).map { "COMMENT=line $it" } + "TITLE=After Cap"
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(block(0, streamInfoPayload(44_100, 16, 44_100L), isLast = false))
        val payload = ByteArrayOutputStream()
        val vendor = "v".toByteArray()
        payload.write(leInt(vendor.size))
        payload.write(vendor)
        payload.write(leInt(comments.size))
        comments.forEach {
            val bytes = it.toByteArray(Charsets.UTF_8)
            payload.write(leInt(bytes.size))
            payload.write(bytes)
        }
        out.write(block(4, payload.toByteArray(), isLast = true))
        val header = out.toByteArray()

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertNull(meta.title)
    }

    @Test
    fun `skips padding blocks before streaminfo`() {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(block(1, ByteArray(7), isLast = false)) // PADDING
        out.write(block(0, streamInfoPayload(192_000, 24, 192_000L * 5), isLast = false))
        out.write(block(4, vorbisPayload(listOf("TITLE=After Padding")), isLast = true))
        val header = out.toByteArray()

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertEquals(192_000, meta.sampleRateHz)
        assertEquals(24, meta.bitDepth)
        assertEquals(5_000L, meta.durationMs)
        assertEquals("After Padding", meta.title)
    }

    @Test
    fun `stops parsing after the last metadata block flag`() {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        // STREAMINFO marked last even though another VORBIS block physically follows.
        out.write(block(0, streamInfoPayload(44_100, 16, 44_100L), isLast = true))
        out.write(block(4, vorbisPayload(listOf("TITLE=Should Not Appear")), isLast = true))
        val header = out.toByteArray()

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertNull(meta.title)
        assertEquals(1_000L, meta.durationMs)
    }

    @Test
    fun `declared block length beyond buffer stops without reading further`() {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(block(0, streamInfoPayload(88_200, 24, 88_200L * 2), isLast = false))
        // VORBIS header declares 0xFFFFFF bytes, far beyond this buffer.
        out.write(byteArrayOf(0x84.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        out.write("TITLE=Never".toByteArray())
        val header = out.toByteArray()

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertEquals(88_200, meta.sampleRateHz)
        assertEquals(2_000L, meta.durationMs)
        assertNull(meta.title)
    }

    @Test
    fun `zero length block does not stall parsing`() {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(block(2, ByteArray(0), isLast = false)) // APPLICATION with empty payload
        out.write(block(0, streamInfoPayload(48_000, 16, 48_000L), isLast = true))
        val header = out.toByteArray()

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertEquals(48_000, meta.sampleRateHz)
        assertEquals(1_000L, meta.durationMs)
    }

    @Test
    fun `decodes maximum 36-bit sample count without overflow`() {
        val maxSamples = (1L shl 36) - 1
        val header = flacWithStreamInfo(sampleRate = 192_000, bitDepth = 32, totalSamples = maxSamples)

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertEquals(192_000, meta.sampleRateHz)
        assertEquals(32, meta.bitDepth)
        assertEquals(maxSamples * 1000L / 192_000L, meta.durationMs)
        assertTrue(meta.durationMs > 0L)
    }

    @Test
    fun `zero sample rate yields zero duration instead of dividing by zero`() {
        val header = flacWithStreamInfo(sampleRate = 0, bitDepth = 24, totalSamples = 1_000_000L)

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertEquals(0L, meta.durationMs)
    }

    @Test
    fun `streaminfo shorter than 18 bytes is ignored`() {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(block(0, streamInfoPayload(96_000, 24, 96_000L).copyOf(17), isLast = true))
        val header = out.toByteArray()

        val meta = AudioHeaderParser.parseFlacHeader(header, header.size)

        assertEquals(44_100, meta.sampleRateHz)
        assertEquals(16, meta.bitDepth)
        assertEquals(0L, meta.durationMs)
    }

    @Test
    fun `parseHeader only parses FLAC when both extension and magic match`() {
        val header = flacWithStreamInfo(tags = listOf("TITLE=Dispatch"))

        assertEquals("Dispatch", AudioHeaderParser.parseHeader(header, header.size, "flac").title)
        assertEquals("Dispatch", AudioHeaderParser.parseHeader(header, header.size, "FLAC").title)
        assertNull(AudioHeaderParser.parseHeader(header, header.size, "mp3").title)
        // The extension is matched literally, so a padded extension is not FLAC.
        assertNull(AudioHeaderParser.parseHeader(header, header.size, "flac ").title)

        val fakeFlac = "fLaC".toByteArray() + ByteArray(64)
        assertEquals(16, AudioHeaderParser.parseHeader(fakeFlac, fakeFlac.size, "mp3").bitDepth)
        assertEquals(24, AudioHeaderParser.parseHeader(fakeFlac, fakeFlac.size, "WAV").bitDepth)
        assertEquals(16, AudioHeaderParser.parseHeader(fakeFlac, fakeFlac.size, "aiff").bitDepth)
    }

    @Test
    fun `parseHeader handles tiny lengths and empty extension`() {
        val header = flacWithStreamInfo(tags = listOf("TITLE=Too Short"))

        assertFalse(AudioHeaderParser.parseHeader(header, 0, "flac").hasUsefulTags)
        assertFalse(AudioHeaderParser.parseHeader(header, 7, "flac").hasUsefulTags)
        assertFalse(AudioHeaderParser.parseHeader(ByteArray(0), 0, "").hasUsefulTags)
        assertFalse(AudioHeaderParser.parseHeader(header, header.size, "").hasUsefulTags)
    }

    @Test
    fun `hasUsefulTags is true only for non blank tags or positive duration`() {
        assertFalse(AudioHeaderParser.HeaderMeta().hasUsefulTags)
        assertFalse(AudioHeaderParser.HeaderMeta(title = "  ", artist = "", album = " ").hasUsefulTags)
        assertTrue(AudioHeaderParser.HeaderMeta(title = "x").hasUsefulTags)
        assertTrue(AudioHeaderParser.HeaderMeta(artist = "x").hasUsefulTags)
        assertTrue(AudioHeaderParser.HeaderMeta(album = "x").hasUsefulTags)
        assertTrue(AudioHeaderParser.HeaderMeta(durationMs = 1L).hasUsefulTags)
        assertFalse(AudioHeaderParser.HeaderMeta(durationMs = -1L).hasUsefulTags)
    }

    @Test fun parsesBothGainComments() {
        val data = flacWithStreamInfo(tags = listOf("replaygain_track_gain=-4.2 dB", "REPLAYGAIN_ALBUM_GAIN=+1 DB"))
        val result = AudioHeaderParser.parseFlacHeader(data, data.size)
        assertEquals(-4.2f, result.replayGainTrackDb)
        assertEquals(1f, result.replayGainAlbumDb)
        assertEquals(null, AudioHeaderParser.gain("NaN"))
    }


    @Test fun subsonicFlatAndNestedGain() {
        val client = SubsonicClient(okhttp3.OkHttpClient())
        val song = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"replayGain":{"trackGain":-3},"REPLAYGAIN_ALBUM_GAIN":"-5 dB"}"""
        ) as kotlinx.serialization.json.JsonObject
        assertEquals(-3f, client.songGain(song, "track"))
        assertEquals(-5f, client.songGain(song, "album"))
        assertEquals(com.auramusic.tv.core.audio.model.ReplayGainMode.OFF,
            com.auramusic.tv.core.data.prefs.UserSettings().replayGainMode)
    }

}
