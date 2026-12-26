package com.auramusic.tv.core.audio.datasource

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File as SmbFile
import java.io.IOException
import java.util.EnumSet

/**
 * Credential resolver injected by core-data so SMB passwords stay out of plain stream URIs.
 */
fun interface NetworkCredentialProvider {
    fun resolve(sourceId: String): NetworkCredentials?
}

data class NetworkCredentials(
    val host: String,
    val port: Int? = null,
    val share: String? = null,
    val username: String = "",
    val password: String = "",
    val domain: String = ""
)

/**
 * Media3 custom DataSource streaming directly over SMB2/3 via SMBJ with full random Seek support.
 * URI format: smb://<sourceId>/<share>/<relative/path/to/track.flac>
 */
@UnstableApi
class SmbDataSource(
    private val credentialProvider: NetworkCredentialProvider
) : BaseDataSource(/* isNetwork = */ true) {

    /**
     * Test seam: local JVM tests substitute a fake SMB layer. Production always uses [SmbJFileOpener].
     */
    internal var fileOpener: SmbFileOpener = SmbJFileOpener

    private var openedFile: SmbFileHandle? = null

    private var currentUri: Uri? = null
    private var fileOffset: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        transferInitializing(dataSpec)

        val sourceId = dataSpec.uri.host ?: throw IOException("Missing SMB sourceId in URI: ${dataSpec.uri}")
        val creds = credentialProvider.resolve(sourceId)
            ?: throw IOException("No SMB credentials found for sourceId=$sourceId")

        val pathSegments = dataSpec.uri.pathSegments
        if (pathSegments.size < 2) {
            throw IOException("Invalid SMB path (expected /share/file): ${dataSpec.uri}")
        }
        val shareName = pathSegments.first()
        val smbRelativePath = pathSegments.drop(1).joinToString("\\")

        try {
            val handle = fileOpener.open(creds, shareName, smbRelativePath).also { openedFile = it }
            val fileSize = handle.size
            if (dataSpec.position > fileSize) {
                throw IOException("Seek position ${dataSpec.position} exceeds SMB file size $fileSize")
            }

            fileOffset = dataSpec.position
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                minOf(dataSpec.length, fileSize - fileOffset)
            } else {
                fileSize - fileOffset
            }

            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (e: Exception) {
            close()
            throw IOException("SMB open failed for ${dataSpec.uri}: ${e.message}", e)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val file = openedFile ?: throw IOException("SMB file not opened")
        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        val bytesRead = try {
            file.read(buffer, fileOffset, offset, toRead)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            // SMBJ surfaces transport/protocol failures as unchecked SMBRuntimeException. The
            // DataSource contract (and Media3's retry/fallback handling) requires IOException.
            throw IOException("SMB read failed at offset $fileOffset", e)
        }
        if (bytesRead <= 0) return C.RESULT_END_OF_INPUT

        fileOffset += bytesRead
        bytesRemaining -= bytesRead
        bytesTransferred(bytesRead)
        return bytesRead
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        val file = openedFile
        openedFile = null
        runCatching { file?.close() }
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

/** Handle over one opened SMB file; abstracted so [SmbDataSource] can be unit-tested on the JVM. */
internal interface SmbFileHandle {
    val size: Long
    fun read(buffer: ByteArray, fileOffset: Long, offset: Int, length: Int): Int
    fun close()
}

internal fun interface SmbFileOpener {
    fun open(credentials: NetworkCredentials, shareName: String, relativePath: String): SmbFileHandle
}

private object SmbJFileOpener : SmbFileOpener {
    override fun open(
        credentials: NetworkCredentials,
        shareName: String,
        relativePath: String
    ): SmbFileHandle {
        val client = SMBClient()
        var connection: Connection? = null
        var session: Session? = null
        var share: DiskShare? = null
        var file: SmbFile? = null
        try {
            val conn = if (credentials.port != null) {
                client.connect(credentials.host, credentials.port)
            } else {
                client.connect(credentials.host)
            }
            connection = conn

            val auth = if (credentials.username.isBlank()) {
                AuthenticationContext.guest()
            } else {
                AuthenticationContext(credentials.username, credentials.password.toCharArray(), credentials.domain)
            }
            val sess = conn.authenticate(auth)
            session = sess

            val diskShare = sess.connectShare(shareName) as? DiskShare
                ?: throw IOException("SMB share '$shareName' is not a DiskShare")
            share = diskShare

            val smbFile = diskShare.openFile(
                relativePath,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            )
            file = smbFile
            val fileSize = smbFile.fileInformation.standardInformation.endOfFile
            return object : SmbFileHandle {
                override val size: Long = fileSize
                override fun read(buffer: ByteArray, fileOffset: Long, offset: Int, length: Int): Int =
                    smbFile.read(buffer, fileOffset, offset, length)
                override fun close() {
                    runCatching { smbFile.close() }
                    runCatching { diskShare.close() }
                    runCatching { sess.close() }
                    runCatching { conn.close() }
                    runCatching { client.close() }
                }
            }
        } catch (e: Exception) {
            runCatching { file?.close() }
            runCatching { share?.close() }
            runCatching { session?.close() }
            runCatching { connection?.close() }
            runCatching { client.close() }
            throw e
        }
    }
}
