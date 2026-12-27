package com.auramusic.tv.core.data.prefs

import com.auramusic.tv.core.audio.model.ReplayGainMode
import org.junit.Assert.*
import org.junit.Test

class AppPreferencesTest {
    @Test fun memoryThresholdAndLowRamFlag() {
        val limit = 2L shl 30
        assertTrue(defaultPerformanceMode(false, limit))
        assertTrue(defaultPerformanceMode(false, limit / 2))
        assertTrue(defaultPerformanceMode(true, limit * 2))
        assertFalse(defaultPerformanceMode(false, limit + 1))
        assertFalse(defaultPerformanceMode(false, 0))
    }

    @Test fun cyclesModesFromOff() {
        val mode = UserSettings().replayGainMode
        assertEquals(ReplayGainMode.TRACK, mode.next())
        assertEquals(ReplayGainMode.ALBUM, mode.next().next())
        assertEquals(ReplayGainMode.OFF, mode.next().next().next())
    }

    @Test fun explicitPreferenceAlwaysWins() {
        assertFalse(resolvePerformanceMode(false) { error("must skip detection") })
        assertTrue(resolvePerformanceMode(true) { error("must skip detection") })
        assertTrue(resolvePerformanceMode(null) { true })
        assertFalse(resolvePerformanceMode(null) { false })
    }

}
