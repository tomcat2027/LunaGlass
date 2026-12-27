package com.auramusic.tv.core.data.scanner

import com.auramusic.tv.core.data.db.TrackEntity
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class CueSheetParserTest {
    private val sheet = """
        TITLE "夜曲"
        PERFORMER "乐团"
        FILE "My Disc.flac" WAVE
          TRACK 01 AUDIO
            TITLE "开场"
            INDEX 01 00:00:00
          TRACK 02 AUDIO
            INDEX 00 01:00:00
            INDEX 01 01:01:15
    """.trimIndent()

    @Test fun framesAndEncodings() {
        for (encoding in listOf("UTF-8", "GB18030")) {
            val parts = CueSheetParser.parse(sheet.toByteArray(charset(encoding)))
            assertEquals("开场", parts.first().title)
            assertEquals("乐团", parts.last().artist)
            assertEquals(61200L, parts.last().start)
        }
    }

    @Test fun rejectsPartialSheets() {
        assertTrue(CueSheetParser.parse(sheet.replace(":15", ":75").toByteArray()).isEmpty())
        assertTrue(CueSheetParser.parse(sheet.substringBefore("INDEX 00").toByteArray()).isEmpty())
    }

    @Test fun replacesWholeFileAndPreservesStream() {
        val dir = createTempDirectory().toFile()
        try {
            File(dir, "album.CUE").writeText("\uFEFF$sheet")
            val row = TrackEntity("1","s","LOCAL","disc","p","content://1","t","a","b",80000)
            val index = CueIndex()
            val rows = index.expand(File(dir, "My Disc.flac"), row)
            assertEquals(listOf(61200L,18800L), rows.map { it.durationMs })
            assertEquals(2, rows.distinctBy { it.filePath }.size)
            assertEquals(2, rows.distinctBy { it.id }.size)
            assertEquals(rows.first().clipEndMs, rows.last().clipStartMs)
            assertTrue(rows.all { it.streamUri == row.streamUri && it.album == "夜曲" })
            assertEquals(listOf(row), index.expand(File(dir, "other.flac"), row))
        } finally { dir.deleteRecursively() }
    }
}
