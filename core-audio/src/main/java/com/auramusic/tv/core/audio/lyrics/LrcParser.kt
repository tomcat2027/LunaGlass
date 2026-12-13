package com.auramusic.tv.core.audio.lyrics

import com.auramusic.tv.core.audio.model.LyricLine

/**
 * Parses standard and bilingual .lrc lyric files with millisecond offset support.
 */
object LrcParser {

    private val timeTagRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val offsetRegex = Regex("""\[offset:([+-]?\d+)]""", RegexOption.IGNORE_CASE)

    fun parse(rawLrc: String?): List<LyricLine> {
        if (rawLrc.isNullOrBlank()) return emptyList()

        var fileOffsetMs = 0L
        val entries = mutableListOf<Pair<Long, String>>()

        rawLrc.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) return@forEach

            offsetRegex.find(trimmed)?.let { match ->
                fileOffsetMs = match.groupValues[1].toLongOrNull() ?: 0L
                return@forEach
            }

            val matches = timeTagRegex.findAll(trimmed).toList()
            if (matches.isEmpty()) return@forEach

            val text = trimmed.replace(timeTagRegex, "").trim()
            if (text.isEmpty()) return@forEach

            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: 0L
                val sec = m.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = m.groupValues[3]
                val ms = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                val totalMs = (min * 60_000L + sec * 1_000L + ms + fileOffsetMs).coerceAtLeast(0L)
                entries.add(totalMs to text)
            }
        }

        // Group identical timestamps for bilingual lyrics (original + translation)
        return entries
            .sortedBy { it.first }
            .groupBy { it.first }
            .map { (ts, lines) ->
                LyricLine(
                    timestampMs = ts,
                    text = lines.first().second,
                    secondaryText = lines.getOrNull(1)?.second
                )
            }
    }

    /**
     * Binary search for the active lyric line index at [positionMs] + [userOffsetMs].
     */
    fun findActiveIndex(lines: List<LyricLine>, positionMs: Long, userOffsetMs: Long = 0L): Int {
        if (lines.isEmpty()) return -1
        val target = positionMs + userOffsetMs
        if (target < lines.first().timestampMs) return 0

        var low = 0
        var high = lines.lastIndex
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timestampMs <= target) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }
}
