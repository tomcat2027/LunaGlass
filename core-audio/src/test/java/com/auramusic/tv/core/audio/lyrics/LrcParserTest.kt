package com.auramusic.tv.core.audio.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [LrcParser]: standard / multi-tag / bilingual .lrc parsing, millisecond offset
 * handling and the binary-search active-line locator used by the Now Playing stage.
 */
class LrcParserTest {

    @Test
    fun `parses standard lrc timestamps in ascending order`() {
        val raw = """
            [00:00.00]First line
            [00:08.50]Second line
            [00:16.20]Third line
        """.trimIndent()

        val lines = LrcParser.parse(raw)

        assertEquals(3, lines.size)
        assertEquals(0L, lines[0].timestampMs)
        assertEquals(8_500L, lines[1].timestampMs)
        assertEquals(16_200L, lines[2].timestampMs)
        assertEquals("Second line", lines[1].text)
    }

    @Test
    fun `expands multiple time tags on a single line`() {
        val raw = "[00:10.00][00:20.00]Repeated chorus"

        val lines = LrcParser.parse(raw)

        assertEquals(2, lines.size)
        assertEquals(10_000L, lines[0].timestampMs)
        assertEquals(20_000L, lines[1].timestampMs)
        assertEquals("Repeated chorus", lines[0].text)
        assertEquals("Repeated chorus", lines[1].text)
    }

    @Test
    fun `groups bilingual lines sharing a timestamp`() {
        val raw = """
            [00:05.00]Hello world
            [00:05.00]你好世界
            [00:09.00]Good night
            [00:09.00]晚安
        """.trimIndent()

        val lines = LrcParser.parse(raw)

        assertEquals(2, lines.size)
        assertEquals("Hello world", lines[0].text)
        assertEquals("你好世界", lines[0].secondaryText)
        assertEquals("Good night", lines[1].text)
        assertEquals("晚安", lines[1].secondaryText)
    }

    @Test
    fun `applies global offset tag`() {
        val raw = """
            [offset:+500]
            [00:01.00]Shifted line
        """.trimIndent()

        val lines = LrcParser.parse(raw)

        assertEquals(1, lines.size)
        assertEquals(1_500L, lines[0].timestampMs)
    }

    @Test
    fun `scales one two and three digit fractions to milliseconds`() {
        val raw = """
            [00:01.5]One digit
            [00:02.25]Two digits
            [00:03.125]Three digits
        """.trimIndent()

        val lines = LrcParser.parse(raw)

        assertEquals(1_500L, lines[0].timestampMs)
        assertEquals(2_250L, lines[1].timestampMs)
        assertEquals(3_125L, lines[2].timestampMs)
    }

    @Test
    fun `ignores blank and malformed lines`() {
        val raw = """

            not a timestamp line
            [00:04.00]Valid line
            []
        """.trimIndent()

        val lines = LrcParser.parse(raw)

        assertEquals(1, lines.size)
        assertEquals(4_000L, lines[0].timestampMs)
        assertEquals("Valid line", lines[0].text)
    }

    @Test
    fun `returns empty list for blank or null input`() {
        assertTrue(LrcParser.parse(null).isEmpty())
        assertTrue(LrcParser.parse("").isEmpty())
        assertTrue(LrcParser.parse("   \n  ").isEmpty())
    }

    @Test
    fun `findActiveIndex handles empty list and pre-roll position`() {
        assertEquals(-1, LrcParser.findActiveIndex(emptyList(), positionMs = 5_000L))

        val lines = LrcParser.parse("[00:03.00]A\n[00:06.00]B\n[00:09.00]C")

        // Before the first timestamp, the first line is considered active.
        assertEquals(0, LrcParser.findActiveIndex(lines, positionMs = 0L))
        assertEquals(0, LrcParser.findActiveIndex(lines, positionMs = 2_999L))
        assertEquals(0, LrcParser.findActiveIndex(lines, positionMs = 3_000L))
        assertEquals(1, LrcParser.findActiveIndex(lines, positionMs = 7_500L))
        assertEquals(2, LrcParser.findActiveIndex(lines, positionMs = 60_000L))
    }

    @Test
    fun `findActiveIndex respects user lyric offset`() {
        val lines = LrcParser.parse("[00:03.00]A\n[00:06.00]B\n[00:09.00]C")

        // +1500ms offset pushes playback 4.5s to the second line
        assertEquals(1, LrcParser.findActiveIndex(lines, positionMs = 4_500L, userOffsetMs = 1_500L))
        // -1500ms offset pulls playback 4.5s back to the first line
        assertEquals(0, LrcParser.findActiveIndex(lines, positionMs = 4_500L, userOffsetMs = -1_500L))
    }

    @Test
    fun `handles negative offset clamping, colon fractions, crlf, bom and unsorted tags`() {
        val raw = "\uFEFF[offset:-5000]\r\n[00:10:50]Later\r\n[00:02.00]Clamped\r\n[00:06.00]   \r\n"

        val lines = LrcParser.parse(raw)

        assertEquals(2, lines.size)
        assertEquals(0L, lines[0].timestampMs)
        assertEquals("Clamped", lines[0].text)
        assertEquals(5_500L, lines[1].timestampMs)
        assertEquals("Later", lines[1].text)
    }
}
