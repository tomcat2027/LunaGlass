package com.auramusic.tv.core.audio.datasource

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

/**
 * Media3 custom DataSource streaming over WebDAV using HTTP Range requests and Basic Auth.
 * URI format: webdav://<sourceId>/<encoded-remote-path>
 */
@UnstableApi
class WebDavDataSource(
    private val okHttpClient: OkHttpClient,
    private val credentialProvider: NetworkCredentialProvider
) : BaseDataSource(/* isNetwork = */ true) {

    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var currentUri: Uri? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        transferInitializing(dataSpec)

        val sourceId = dataSpec.uri.host ?: throw IOException("Missing WebDAV sourceId: ${dataSpec.uri}")
        val creds = credentialProvider.resolve(sourceId)
            ?: throw IOException("No WebDAV credentials found for sourceId=$sourceId")

        val rawHost = creds.host.trim().trimEnd('/')
        val baseUrl = if (rawHost.startsWith("http://", true) || rawHost.startsWith("https://", true)) {
            rawHost
        } else {
            "http://$rawHost"
        }
        val remotePath = dataSpec.uri.encodedPath.orEmpty()
        // Scanner paths are absolute on the server, including any configured base folder.
        val targetUrl = baseUrl.toHttpUrl().newBuilder().encodedPath(remotePath).build()

        val reqBuilder = Request.Builder().url(targetUrl).header("Accept-Encoding", "identity")
        if (creds.username.isNotBlank()) {
            reqBuilder.header("Authorization", Credentials.basic(creds.username, creds.password))
        }
        if (dataSpec.position > 0 || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            val rangeEnd = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                (dataSpec.position + dataSpec.length - 1).toString()
            } else {
                ""
            }
            reqBuilder.header("Range", "bytes=${dataSpec.position}-$rangeEnd")
        }

        try {
            val resp = okHttpClient.newCall(reqBuilder.build()).execute()
            response = resp
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("WebDAV HTTP ${resp.code} for $targetUrl")
            }
            val body = resp.body ?: throw IOException("Empty WebDAV response body")
            val stream = body.byteStream()
            inputStream = stream
            // Some servers ignore Range and return the entire file. Honour the requested offset.
            val skip = if (resp.code == 200) dataSpec.position else 0L
            bytesRemaining = prepareWebDavRange(stream, skip, body.contentLength(), dataSpec.length)
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (e: Exception) {
            close()
            throw IOException("WebDAV open failed: ${e.message}", e)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = inputStream ?: throw IOException("WebDAV stream closed")
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        val readCount = stream.read(buffer, offset, toRead)
        if (readCount == -1) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= readCount
        }
        bytesTransferred(readCount)
        return readCount
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        runCatching { inputStream?.close() }
        runCatching { response?.close() }
        inputStream = null
        response = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

internal fun prepareWebDavRange(stream: InputStream, skip: Long, length: Long, requested: Long): Long {
    if (skip < 0) throw IOException("Invalid negative WebDAV seek offset: $skip")
    if (length >= 0 && skip > length) throw IOException("WebDAV seek beyond end of file")
    var pending = skip
    while (pending > 0) {
        val skipped = stream.skip(pending)
        if (skipped > 0) pending -= skipped
        else if (stream.read() == -1) throw IOException("Incomplete WebDAV response")
        else pending--
    }
    return when {
        length < 0 -> requested
        requested < 0 -> length - skip
        else -> minOf(length - skip, requested)
    }
}
