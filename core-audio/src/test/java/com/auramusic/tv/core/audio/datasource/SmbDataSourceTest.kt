package com.auramusic.tv.core.audio.datasource

import android.net.TestUri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * JVM tests for [SmbDataSource]'s URI/range/read/close logic using the [SmbDataSource.fileOpener]
 * test seam and a minimal Android-free Uri. Real SMBJ network I/O is replaced by a fake handle.
 */
class SmbDataSourceTest {

    private class FakeHandle(
        override val size: Long,
        val data: ByteArray = ByteArray(0)
    ) : SmbFileHandle {
        var closed = 0
        var readFailure: Throwable? = null
        val reads = mutableListOf<Triple<Long, Int, Int>>()

        override fun read(buffer: ByteArray, fileOffset: Long, offset: Int, length: Int): Int {
            reads += Triple(fileOffset, offset, length)
            readFailure?.let { throw it }
            if (fileOffset >= data.size) return -1
            val count = minOf(length.toLong(), data.size - fileOffset).toInt()
            System.arraycopy(data, fileOffset.toInt(), buffer, offset, count)
            return count
        }

        override fun close() {
            closed++
        }
    }

    private class FakeOpener : SmbFileOpener {
        var handle: SmbFileHandle? = null
        var failure: Throwable? = null
        val calls = mutableListOf<Triple<NetworkCredentials, String, String>>()

        override fun open(
            credentials: NetworkCredentials,
            shareName: String,
            relativePath: String
        ): SmbFileHandle {
            calls += Triple(credentials, shareName, relativePath)
            failure?.let { throw it }
            return handle ?: error("No fake handle configured")
        }
    }

    private val creds = NetworkCredentials(
        host = "nas.local",
        port = 445,
        share = "My Share",
        username = "user",
        password = "pw",
        domain = "WORKGROUP"
    )

    private fun uri(
        sourceId: String? = "src-1",
        segments: List<String> = listOf("share", "dir", "song.flac")
    ): TestUri = TestUri(
        raw = "smb://${sourceId.orEmpty()}/${segments.joinToString("/")}",
        scheme = "smb",
        host = sourceId,
        segments = segments
    )

    private fun source(opener: FakeOpener, credentials: NetworkCredentials? = creds): SmbDataSource =
        SmbDataSource { credentials }.also { it.fileOpener = opener }

    private fun spec(
        uri: TestUri,
        position: Long = 0L,
        length: Long = C.LENGTH_UNSET.toLong()
    ) = DataSpec(uri, position, length)

    @Test
    fun `open maps path segments and credentials to the opener`() {
        val opener = FakeOpener().apply { handle = FakeHandle(size = 10) }
        val uri = uri(segments = listOf("My Share", "音乐 库", "夜曲.flac"))
        val source = source(opener)

        assertEquals(10L, source.open(spec(uri)))

        val call = opener.calls.single()
        assertEquals(creds, call.first)
        assertEquals("My Share", call.second)
        assertEquals("音乐 库\\夜曲.flac", call.third)
        assertEquals(uri, source.getUri())
        source.close()
    }

    @Test
    fun `open computes remaining bytes for position and length`() {
        val uri = uri()
        val opener = FakeOpener()
        val source = source(opener)

        opener.handle = FakeHandle(size = 100)
        assertEquals(20L, source.open(spec(uri, position = 10, length = 20)))
        source.close()

        opener.handle = FakeHandle(size = 100)
        assertEquals(10L, source.open(spec(uri, position = 90, length = 20)))
        source.close()

        opener.handle = FakeHandle(size = 100)
        assertEquals(60L, source.open(spec(uri, position = 40)))
        source.close()

        opener.handle = FakeHandle(size = 100)
        assertEquals(0L, source.open(spec(uri, position = 100)))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(8), 0, 8))
        source.close()

        val beyond = FakeHandle(size = 100)
        opener.handle = beyond
        val error = runCatching { source.open(spec(uri, position = 101)) }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(error!!.message!!.contains("exceeds SMB file size 100"))
        assertEquals(1, beyond.closed)
    }

    @Test
    fun `open rejects missing credentials and invalid paths before calling the opener`() {
        val opener = FakeOpener().apply { handle = FakeHandle(size = 10) }

        val noCreds = runCatching { source(opener, credentials = null).open(spec(uri())) }.exceptionOrNull()
        assertTrue(noCreds is IOException)
        assertTrue(noCreds!!.message!!.contains("No SMB credentials found for sourceId=src-1"))

        val missingHost = TestUri("smb:///share/file", "smb", null, listOf("share", "file"))
        val noHost = runCatching { source(opener).open(spec(missingHost)) }.exceptionOrNull()
        assertTrue(noHost is IOException)
        assertTrue(noHost!!.message!!.contains("Missing SMB sourceId"))

        val oneSegment = runCatching { source(opener).open(spec(uri(segments = listOf("share")))) }
            .exceptionOrNull()
        assertTrue(oneSegment is IOException)
        assertTrue(oneSegment!!.message!!.contains("Invalid SMB path"))

        val noSegments = runCatching { source(opener).open(spec(uri(segments = emptyList()))) }
            .exceptionOrNull()
        assertTrue(noSegments is IOException)
        assertTrue(noSegments!!.message!!.contains("Invalid SMB path"))

        assertTrue(opener.calls.isEmpty())
    }

    @Test
    fun `open wraps opener failures into IOException`() {
        val opener = FakeOpener().apply { failure = IOException("connect refused") }
        val source = source(opener)

        val error = runCatching { source.open(spec(uri())) }.exceptionOrNull()

        assertTrue(error is IOException)
        assertTrue(error!!.message!!.contains("SMB open failed for smb://src-1/share/dir/song.flac"))
        assertEquals("connect refused", error.cause?.message)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(4), 0, 4))
        source.close()

        opener.failure = IllegalStateException("boom")
        val runtime = runCatching { source.open(spec(uri())) }.exceptionOrNull()
        assertTrue(runtime is IOException)
        assertTrue(runtime!!.cause is IllegalStateException)
        assertTrue(runtime.message!!.contains("boom"))
    }

    @Test
    fun `read streams chunks respects position and reports transfer callbacks`() {
        val data = ByteArray(100) { it.toByte() }
        val handle = FakeHandle(size = 100, data = data)
        val opener = FakeOpener().apply { this.handle = handle }
        val source = source(opener)
        val events = mutableListOf<String>()
        source.addTransferListener(object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                events += "init"
            }
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                events += "start"
            }
            override fun onBytesTransferred(
                source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int
            ) {
                events += "bytes:$bytesTransferred"
            }
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                events += "end"
            }
        })

        assertEquals(20L, source.open(spec(uri(), position = 10, length = 20)))

        val buffer = ByteArray(32) { -1 }
        assertEquals(10, source.read(buffer, 4, 10))
        assertArrayEquals(data.copyOfRange(10, 20), buffer.copyOfRange(4, 14))
        assertEquals(10, source.read(buffer, 0, 200))
        assertArrayEquals(data.copyOfRange(20, 30), buffer.copyOfRange(0, 10))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(buffer, 0, 1))
        assertEquals(0, source.read(buffer, 0, 0))

        source.close()

        assertEquals(listOf("init", "start", "bytes:10", "bytes:10", "end"), events)
        assertEquals(
            listOf(Triple(10L, 4, 10), Triple(20L, 0, 10)),
            handle.reads
        )
    }

    @Test
    fun `read before open and after close follows the data source contract`() {
        val opener = FakeOpener()
        val source = source(opener)
        assertNull(source.getUri())
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(4), 0, 4))
        assertEquals(0, source.read(ByteArray(4), 0, 0))

        val handle = FakeHandle(size = 10, data = ByteArray(10) { it.toByte() })
        opener.handle = handle
        source.open(spec(uri()))
        assertEquals(4, source.read(ByteArray(4), 0, 4))

        source.close()
        assertEquals(1, handle.closed)
        source.close()
        assertEquals(1, handle.closed)

        val error = runCatching { source.read(ByteArray(4), 0, 4) }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("SMB file not opened", error!!.message)
    }

    @Test
    fun `read wraps unchecked SMB failures into IOException`() {
        val handle = FakeHandle(size = 10, data = ByteArray(10))
        val source = source(FakeOpener().apply { this.handle = handle })
        source.open(spec(uri()))

        handle.readFailure = IllegalStateException("connection reset")
        val wrapped = runCatching { source.read(ByteArray(4), 0, 4) }.exceptionOrNull()
        assertTrue(wrapped is IOException)
        assertTrue(wrapped!!.message!!.contains("SMB read failed at offset 0"))
        assertTrue(wrapped.cause is IllegalStateException)

        handle.readFailure = IOException("io boom")
        val io = runCatching { source.read(ByteArray(4), 0, 4) }.exceptionOrNull()
        assertTrue(io is IOException)
        assertEquals("io boom", io!!.message)
        source.close()
    }

    @Test
    fun `reopen after close resets offsets and reads from the new file`() {
        val opener = FakeOpener()
        val source = source(opener)
        opener.handle = FakeHandle(size = 100, data = ByteArray(100) { it.toByte() })
        source.open(spec(uri(), position = 0, length = 50))
        source.read(ByteArray(10), 0, 10)
        source.close()

        val second = FakeHandle(size = 100, data = ByteArray(100) { (it + 1).toByte() })
        opener.handle = second
        assertEquals(5L, source.open(spec(uri(), position = 3, length = 5)))

        val buffer = ByteArray(5)
        assertEquals(5, source.read(buffer, 0, 5))
        assertArrayEquals(byteArrayOf(4, 5, 6, 7, 8), buffer)
        assertEquals(Triple(3L, 0, 5), second.reads.single())
        source.close()
    }

    @Test
    fun `close without open is safe and idempotent`() {
        val source = source(FakeOpener())
        source.close()
        source.close()
        assertNull(source.getUri())
    }
}
