package com.auramusic.tv.core.data.scanner

import com.auramusic.tv.core.data.db.TrackEntity
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

internal object CueSheetParser {
    data class Part(val file: String, val number: Int, val start: Long,
                    val title: String?, val artist: String?, val album: String?)

    private val fileLine = Regex("""FILE\s+(?:"([^"]+)"|(.+))\s+\S+""", RegexOption.IGNORE_CASE)
    private val index = Regex("""INDEX\s+01\s+(\d{1,6}):(\d\d):(\d\d)""", RegexOption.IGNORE_CASE)

    fun parse(bytes: ByteArray): List<Part> {
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            bytes.toString(Charset.forName("GB18030"))
        }
        var file = ""
        var album: String? = null
        var performer: String? = null
        var title: String? = null
        var artist: String? = null
        var number: Int? = null
        var pending = false
        val parts = mutableListOf<Part>()
        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            val line = raw.trim()
            val fields = line.split(Regex("\\s+"), limit = 2)
            val value = fields.getOrNull(1)?.removeSurrounding("\"") ?: continue
            when (fields.first().uppercase()) {
                "FILE" -> {
                    if (pending) return emptyList()
                    val match = fileLine.matchEntire(line) ?: return emptyList()
                    file = match.groupValues[1].ifEmpty { match.groupValues[2] }
                    number = null
                }
                "TITLE" -> if (number == null) album = value else title = value
                "PERFORMER" -> if (number == null) performer = value else artist = value
                "TRACK" -> {
                    if (pending || !value.endsWith("AUDIO", true)) return emptyList()
                    number = value.takeWhile { it.isDigit() }.toIntOrNull() ?: return emptyList()
                    pending = true
                    title = null
                    artist = null
                }
                "INDEX" -> {
                    if (!value.startsWith("01")) continue
                    val match = index.matchEntire(line) ?: return emptyList()
                    val (m, s, f) = match.groupValues.drop(1).map(String::toLong)
                    if (!pending || file.isBlank() || s >= 60 || f >= 75) return emptyList()
                    val start = (m * 60 + s) * 1000 + f * 1000 / 75
                    parts += Part(file, number ?: return emptyList(), start, title, artist ?: performer, album)
                    pending = false
                }
            }
        }
        return if (pending) emptyList() else parts
    }
}

// One directory listing per scan folder, including MediaStore-only entries.
internal class CueIndex {
    private val folders = mutableMapOf<File, Map<String, List<CueSheetParser.Part>>>()

    fun expand(file: File?, row: TrackEntity): List<TrackEntity> {
        val original = listOf(row)
        val dir = file?.parentFile ?: return original
        val sheets = folders.getOrPut(dir) {
            val result = mutableMapOf<String, List<CueSheetParser.Part>>()
            dir.listFiles()?.filter { it.extension.equals("cue", true) && it.length() <= 2_097_152 }
                ?.sortedBy { it.name }?.forEach { cue ->
                    val parts = runCatching { CueSheetParser.parse(cue.readBytes()) }.getOrNull()
                    parts?.groupBy { it.file.removePrefix("./").lowercase() }
                        ?.forEach { (name, tracks) -> result.putIfAbsent(name, tracks) }
                }
            result
        }
        val parts = sheets[file.name.lowercase()] ?: return original
        if (parts.zipWithNext().any { (a, b) -> a.start >= b.start || a.number >= b.number } ||
            (row.durationMs > 0 && parts.last().start >= row.durationMs)) return original
        return parts.mapIndexed { i, part ->
            val end = parts.getOrNull(i + 1)?.start ?: 0L
            val suffix = "#cue-" + part.number.toString().padStart(2, '0')
            row.copy(id = row.id + suffix, filePath = row.filePath + suffix,
                title = part.title ?: "${row.title} ${part.number}",
                artist = part.artist ?: row.artist, album = part.album ?: row.album,
                clipStartMs = part.start, clipEndMs = end,
                durationMs = ((if (end == 0L) row.durationMs else end) - part.start).coerceAtLeast(0))
        }
    }
}
