package com.auramusic.tv.core.data.search

import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.SourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinInitialsTest {

    private fun sampleTrack(title: String, artist: String, album: String = "测试专辑") = AudioTrack(
        id = "t1",
        sourceId = "s1",
        sourceType = SourceType.LOCAL,
        filePath = "/music/t1.flac",
        streamUri = "file:///music/t1.flac",
        title = title,
        artist = artist,
        album = album,
        durationMs = 180_000L
    )

    @Test
    fun extractsChinesePinyinInitials() {
        assertEquals("ZJL", PinyinInitials.extractInitials("周杰伦"))
        assertEquals("QT", PinyinInitials.extractInitials("晴天"))
        assertEquals("ZWCS", PinyinInitials.extractInitials("中文测试"))
    }

    @Test
    fun extractsEnglishWordInitials() {
        assertEquals("GVA", PinyinInitials.extractInitials("Goldberg Variations: Aria"))
        assertEquals("MMPG", PinyinInitials.extractInitials("Morning Mood (Peer Gynt)"))
    }

    @Test
    fun matchesByChineseInitialsAndEnglishInitialsAndSubstring() {
        val cnTrack = sampleTrack(title = "晴天", artist = "周杰伦", album = "叶惠美")
        assertTrue(PinyinInitials.matches(cnTrack, "QT"))
        assertTrue(PinyinInitials.matches(cnTrack, "zjl"))
        assertTrue(PinyinInitials.matches(cnTrack, "yhm"))
        assertTrue(PinyinInitials.matches(cnTrack, "晴"))
        assertFalse(PinyinInitials.matches(cnTrack, "XYZ"))

        val enTrack = sampleTrack(title = "Goldberg Variations: Aria", artist = "Shelley Katz", album = "Bach")
        assertTrue(PinyinInitials.matches(enTrack, "GV"))
        assertTrue(PinyinInitials.matches(enTrack, "sk"))
        assertTrue(PinyinInitials.matches(enTrack, "gold"))
        assertFalse(PinyinInitials.matches(enTrack, "mozart"))
    }
}
