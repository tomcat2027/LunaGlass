package com.auramusic.tv.core.data.scanner

import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.data.db.TrackEntity
import com.auramusic.tv.core.data.prefs.sessionIds
import org.junit.Assert.*
import org.junit.Test

class ScanAndSessionTest {
    private val fresh = TrackEntity("a", "usb", "LOCAL", "audio", "root", "file:///audio", "new", "artist", "album", 123)
    private val previous = fresh.copy(title = "old", addedAt = 1, isFavorite = true,
        isOfflineHidden = true, embeddedLyrics = "user lyrics")

    @Test fun refreshKeepsUserDataAndRestoresVisibility() {
        assertEquals(previous.copy(title = "new", isOfflineHidden = false), fresh.mergeScan(previous))
        assertEquals(fresh, fresh.mergeScan(null))
        assertEquals(fresh, fresh.mergeScan(previous.copy(filePath = "another")))
        assertEquals(fresh, fresh.mergeScan(previous.copy(sourceId = "nas")))
    }

    @Test fun sessionIncludesActiveTrackBeyondOriginalLimit() {
        val queue = List(1000) { fresh.copy(id = "$it").toAudioTrack() }
        for (i in listOf(0, 199, 200, 500, 999)) {
            val window = PlaybackState(queue[i], queue, i).sessionIds()
            assertEquals(200, window.size)
            assertTrue("$i" in window)
            assertEquals(window.first().toInt() + 199, window.last().toInt())
        }
        assertTrue(PlaybackState().sessionIds().isEmpty())
    }
}
