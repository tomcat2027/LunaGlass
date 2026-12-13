package com.auramusic.tv.core.data.telemetry

import com.auramusic.tv.core.data.prefs.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryTrackerTest {

    @Test
    fun telemetryDefaultsToEnabledForAnonymousMetrics() {
        assertTrue(UserSettings().telemetryEnabled)
    }

    @Test
    fun sanitizePropsStripsSensitiveAndMediaMetadataKeys() {
        val raw = mapOf(
            "page" to "library",
            "codec" to "FLAC",
            "title" to "Secret Song Name",
            "artist" to "Private Artist",
            "album" to "Private Album",
            "host" to "192.168.1.10:4533",
            "password" to "hunter2",
            "serverUrl" to "http://nas.local",
            "userToken" to "abc123"
        )
        val clean = TelemetrySanitizer.sanitizeProps(raw)
        assertEquals(mapOf("page" to "library", "codec" to "FLAC"), clean)
        assertFalse(clean.containsKey("title"))
        assertFalse(clean.containsKey("artist"))
        assertFalse(clean.containsKey("host"))
        assertFalse(clean.containsKey("password"))
        assertFalse(clean.containsKey("serverUrl"))
        assertFalse(clean.containsKey("userToken"))
    }

    @Test
    fun trimRingBufferKeepsMostRecentEventsOnly() {
        val lines = (1..600).map { "line_$it" }
        val trimmed = TelemetrySanitizer.trimRingBuffer(lines, 500)
        assertEquals(500, trimmed.size)
        assertEquals("line_101", trimmed.first())
        assertEquals("line_600", trimmed.last())
    }

    @Test
    fun formatUtcDayProducesIsoDate() {
        // 2026-01-15T00:00:00Z = 1768435200000L
        assertEquals("2026-01-15", TelemetrySanitizer.formatUtcDay(1_768_435_200_000L))
        assertTrue(TelemetrySanitizer.formatUtcDay(System.currentTimeMillis()).matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
    }

    @Test
    fun collectingDuringUploadPreservesTheBatchUntilAcknowledged() {
        val queue = listOf("upload-1", "upload-2", "old", "recent")
        val updated = TelemetrySanitizer.appendEvent(queue, "new", limit = 4, inFlightCount = 2)
        assertEquals(listOf("upload-1", "upload-2", "recent", "new"), updated)
        assertEquals(listOf("recent", "new"), updated.drop(2))
    }
}
