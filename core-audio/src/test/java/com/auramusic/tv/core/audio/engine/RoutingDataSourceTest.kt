package com.auramusic.tv.core.audio.engine

import android.net.TestUri
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * JVM tests for [RoutingDataSource]: scheme-based selection of the SMB/WebDAV/default data source
 * and transfer-listener / read / uri / close delegation.
 */
class RoutingDataSourceTest {

    private class FakeDataSource(
        private val uri: Uri? = null,
        private val openResult: Long = 10L,
        private val openFailure: Throwable? = null
    ) : DataSource {
        val listeners = mutableListOf<TransferListener>()
        var opened = 0
        var closed = 0
        var reads = 0
        var readResult = 5
        var lastSpec: DataSpec? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
        }

        override fun open(dataSpec: DataSpec): Long {
            opened++
            lastSpec = dataSpec
            openFailure?.let { throw it }
            return openResult
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            reads++
            return readResult
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            closed++
        }
    }

    private class RoutingHarness {
        val defaultSources = mutableListOf<FakeDataSource>()
        val smbSources = mutableListOf<FakeDataSource>()
        val webDavSources = mutableListOf<FakeDataSource>()
        var smbFailure: Throwable? = null
        var smbUri: Uri? = null
        val routing = RoutingDataSource(
            defaultFactory = DataSource.Factory { FakeDataSource().also { defaultSources += it } },
            smbFactory = { FakeDataSource(uri = smbUri, openFailure = smbFailure).also { smbSources += it } },
            webDavFactory = { FakeDataSource().also { webDavSources += it } }
        )
    }

    private fun spec(scheme: String?, segments: List<String> = listOf("share", "a.flac")): DataSpec {
        val host = "src-1"
        val raw = if (scheme == null) segments.joinToString("/") else "$scheme://$host/${segments.joinToString("/")}"
        return DataSpec(TestUri(raw, scheme, host, segments), 0L, C.LENGTH_UNSET.toLong())
    }

    @Test
    fun `open routes by scheme case-insensitively`() {
        val harness = RoutingHarness()
        val routing = harness.routing

        routing.open(spec("smb"))
        assertEquals(1, harness.smbSources.size)
        assertEquals(0, harness.defaultSources.size)
        assertEquals(0, harness.webDavSources.size)
        routing.close()

        routing.open(spec("SMB"))
        assertEquals(2, harness.smbSources.size)
        routing.close()

        routing.open(spec("webdav"))
        assertEquals(1, harness.webDavSources.size)
        routing.close()

        routing.open(spec("WebDAV"))
        assertEquals(2, harness.webDavSources.size)
        routing.close()

        listOf("http", "https", "file", "content", "webdavx", null).forEach { scheme ->
            val before = harness.defaultSources.size
            routing.open(spec(scheme))
            assertEquals("scheme=$scheme should use the default source", before + 1, harness.defaultSources.size)
            routing.close()
        }
        assertEquals(2, harness.smbSources.size)
        assertEquals(2, harness.webDavSources.size)
    }

    @Test
    fun `listeners read uri and close are delegated to the active source`() {
        val harness = RoutingHarness()
        val routing = harness.routing
        val first = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) = Unit
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }
        val second = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) = Unit
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }
        routing.addTransferListener(first)
        routing.addTransferListener(second)
        assertNull(routing.uri)
        val smbUri = TestUri("smb://src-1/share/a.flac", "smb", "src-1", listOf("share", "a.flac"))
        harness.smbUri = smbUri
        assertEquals(C.RESULT_END_OF_INPUT, routing.read(ByteArray(4), 0, 4))

        val spec = spec("smb")
        assertEquals(10L, routing.open(spec))
        val source = harness.smbSources.single()
        assertEquals(1, source.opened)
        assertSame(spec, source.lastSpec)
        assertEquals(listOf(first, second), source.listeners)

        source.readResult = 7
        assertEquals(7, routing.read(ByteArray(4), 0, 4))
        assertEquals(1, source.reads)
        assertSame(smbUri, routing.uri)

        routing.close()
        assertEquals(1, source.closed)
        assertNull(routing.uri)
        assertEquals(C.RESULT_END_OF_INPUT, routing.read(ByteArray(4), 0, 4))
        routing.close()
        assertEquals(1, source.closed)
    }

    @Test
    fun `open failure propagates and close still releases the active source`() {
        val harness = RoutingHarness()
        harness.smbFailure = IOException("boom")

        val error = runCatching { harness.routing.open(spec("smb")) }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals("boom", error!!.message)
        assertEquals(1, harness.smbSources.single().opened)
        harness.routing.close()
        assertEquals(1, harness.smbSources.single().closed)
    }

    @Test
    fun `default factory creates a fresh source for every open`() {
        val harness = RoutingHarness()
        val routing = harness.routing

        routing.open(spec("http"))
        routing.close()
        routing.open(spec("file"))
        routing.close()

        assertEquals(2, harness.defaultSources.size)
        assertTrue(harness.defaultSources.all { it.opened == 1 && it.closed == 1 })
        assertTrue(harness.smbSources.isEmpty())
        assertTrue(harness.webDavSources.isEmpty())
    }
}
