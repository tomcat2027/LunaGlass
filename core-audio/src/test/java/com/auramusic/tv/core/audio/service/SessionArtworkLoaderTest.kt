package com.auramusic.tv.core.audio.service

import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class SessionArtworkLoaderTest {
    @Test
    fun `coverless metadata supersedes a pending cover`() = runBlocking {
        var cancelled = false
        val loader = SessionArtworkLoader(this, { null }) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val pending = loader.loadBitmapFromMetadata(metadataWithArtwork())
        yield()
        assertFalse(pending.isDone)

        val coverless = loader.loadBitmapFromMetadata(MediaMetadata.EMPTY)
        yield()

        assertTrue(coverless.isDone)
        assertNull(coverless.get())
        assertTrue(pending.isCancelled)
        assertTrue(cancelled)
    }

    @Test
    fun `metadata and notification requests share a pending cover load`() = runBlocking {
        val finishLoad = CompletableDeferred<Unit>()
        var loads = 0
        val loader = SessionArtworkLoader(this, { null }) {
            loads++
            finishLoad.await()
            null
        }

        val first = loader.loadBitmapFromMetadata(metadataWithArtwork())
        val second = loader.loadBitmapFromMetadata(metadataWithArtwork())
        finishLoad.complete(Unit)
        yield()

        assertSame(first, second)
        assertTrue(first.isDone)
        assertEquals(1, loads)
    }

    @Test
    fun `an unreadable image leaves the session without artwork`() = runBlocking {
        val loader = SessionArtworkLoader(this, { null }) {
            error("Unreadable image")
        }

        val result = loader.loadBitmapFromMetadata(metadataWithArtwork())
        yield()

        assertTrue(result.isDone)
        assertNull(result.get())
    }

    private fun metadataWithArtwork(): MediaMetadata = MediaMetadata.Builder()
        .setArtworkData(byteArrayOf(1, 2, 3), MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        .build()
}
