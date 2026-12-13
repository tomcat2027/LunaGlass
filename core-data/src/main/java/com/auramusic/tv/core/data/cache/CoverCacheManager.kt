package com.auramusic.tv.core.data.cache

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.crossfade
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages 4K-aware WebP cover art caching:
 * - List thumbnails: 400x400px WebP
 * - Now Playing high-res cover: 1024x1024px WebP
 * - Disk quota: 200MB / 500MB / 1GB with one-click clear.
 */
@Singleton
class CoverCacheManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val cacheRoot = File(context.cacheDir, "aura_cover_cache")
    private val webpDir = File(cacheRoot, "webp")

    fun buildImageLoader(cacheLimitMb: Int): ImageLoader {
        val maxBytes = cacheLimitMb.coerceIn(200, 1024).toLong() * 1024L * 1024L
        return ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheRoot.toOkioPath())
                    .maxSizeBytes(maxBytes)
                    .build()
            }
            .crossfade(true)
            .build()
    }

    /**
     * Compresses an extracted cover bitmap to WebP at either 400px (list) or 1024px (player).
     */
    suspend fun saveCompressedCover(
        key: String,
        source: Bitmap,
        isPlayerFullRes: Boolean
    ): String = withContext(Dispatchers.IO) {
        webpDir.mkdirs()
        val targetSize = if (isPlayerFullRes) PLAYER_COVER_PX else LIST_THUMB_PX
        val suffix = if (isPlayerFullRes) "1024" else "400"
        val outFile = File(webpDir, "${key.hashCode()}_$suffix.webp")

        val scaled = if (source.width > targetSize || source.height > targetSize) {
            Bitmap.createScaledBitmap(source, targetSize, targetSize, true)
        } else {
            source
        }

        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }

        FileOutputStream(outFile).use { fos ->
            scaled.compress(format, 86, fos)
        }
        outFile.toURI().toString()
    }

    suspend fun getCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        if (!cacheRoot.exists()) return@withContext 0L
        cacheRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun clearAllCache() = withContext(Dispatchers.IO) {
        cacheRoot.deleteRecursively()
        cacheRoot.mkdirs()
    }

    companion object {
        const val LIST_THUMB_PX = 400
        const val PLAYER_COVER_PX = 1024
    }
}
