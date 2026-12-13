package com.auramusic.tv.core.audio.service

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util.isBitmapFactorySupportedMimeType
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shares the active track's preview between the Media3 session and its notification. */
@UnstableApi
internal class SessionArtworkLoader(
    private val scope: CoroutineScope,
    private val resolveCover: (Uri) -> String?,
    private val loadArtwork: suspend (Any) -> Bitmap?
) : BitmapLoader {
    private data class Request(
        val key: Uri?,
        val embedded: ByteArray?,
        val future: ListenableFuture<Bitmap?>
    )

    private var currentRequest: Request? = null

    override fun supportsMimeType(mimeType: String): Boolean =
        isBitmapFactorySupportedMimeType(mimeType)

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap> =
        requestArtwork(metadata.artworkUri, metadata.artworkData).asMedia3Future()

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        requestArtwork(uri, null).asMedia3Future()

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        requestArtwork(null, data).asMedia3Future()

    private fun requestArtwork(key: Uri?, embedded: ByteArray?): ListenableFuture<Bitmap?> {
        val source = key?.let(resolveCover)
        val previous = currentRequest
        if (source == null && embedded == null) {
            currentRequest = null
            previous?.future?.cancel(false)
            // Media3 1.6.1 clears its pending callback when it receives a new future.
            return Futures.immediateFuture(null)
        }
        if (previous != null && previous.key == key && previous.embedded.contentEquals(embedded)) {
            return previous.future
        }
        previous?.future?.cancel(false)

        val future = SettableFuture.create<Bitmap?>()
        currentRequest = Request(key, embedded, future)
        val job = scope.launch {
            val bitmap = source?.let { tryLoad(it) } ?: embedded?.let { tryLoad(it) }
            future.set(bitmap)
        }
        future.addListener({ if (future.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        job.invokeOnCompletion { if (it != null) future.cancel(false) }
        return future
    }

    private suspend fun tryLoad(model: Any): Bitmap? = try {
        loadArtwork(model)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    // Both Media3 1.6.1 session/notification consumers accept an absent bitmap from the future.
    @Suppress("UNCHECKED_CAST")
    private fun ListenableFuture<Bitmap?>.asMedia3Future(): ListenableFuture<Bitmap> =
        this as ListenableFuture<Bitmap>
}

private const val MAX_ARTWORK_DIMENSION = 256

internal suspend fun loadSessionArtwork(context: Context, model: Any): Bitmap? =
    withContext(Dispatchers.IO) {
        val request = ImageRequest.Builder(context)
            .data(model)
            .size(MAX_ARTWORK_DIMENSION)
            .scale(Scale.FIT)
            .precision(Precision.EXACT)
            .allowHardware(false)
            .build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult
            ?: return@withContext null
        val image = result.image
        val longestEdge = maxOf(image.width, image.height)
        if (image.width <= 0 || image.height <= 0) return@withContext null
        val width = (image.width.toLong() * MAX_ARTWORK_DIMENSION / longestEdge)
            .toInt().coerceIn(1, image.width)
        val height = (image.height.toLong() * MAX_ARTWORK_DIMENSION / longestEdge)
            .toInt().coerceIn(1, image.height)
        image.toBitmap(width, height, Bitmap.Config.ARGB_8888)
    }
