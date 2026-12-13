package com.auramusic.tv.core.data.search

import com.auramusic.tv.core.audio.model.AudioTrack
import java.nio.charset.Charset

/**
 * Zero-dependency Chinese Pinyin first-letter + English word-initial + substring matcher
 * optimized for TV D-pad A–Z / 0–9 fast search.
 *
 * Examples:
 * - "周杰伦" -> initials "ZJL" (matches "z", "zj", "zjl")
 * - "Goldberg Variations: Aria" -> initials "GVA" (matches "gv", "gold", "aria")
 * - "中文测试_第二首" -> initials "ZWCSDES" (matches "zw", "zwcs", "des")
 */
object PinyinInitials {

    private val gb2312Charset: Charset? = runCatching { Charset.forName("GB2312") }.getOrNull()

    // Standard GB2312 Level-1 Hanzi phonetic boundary table (23 initials; I/U/V have no Mandarin initial)
    private val secPosValueList = intArrayOf(
        1601, 1637, 1833, 2078, 2274, 2302, 2433, 2594, 2787,
        3106, 3212, 3472, 3635, 3722, 3730, 3858, 4027, 4086,
        4390, 4558, 4684, 4925, 5249, 5600
    )
    private val firstLetters = charArrayOf(
        'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'J',
        'K', 'L', 'M', 'N', 'O', 'P', 'Q', 'R', 'S',
        'T', 'W', 'X', 'Y', 'Z'
    )

    /**
     * Extracts uppercase searchable initials from a mixed Chinese/English/digit string:
     * - Each CJK character contributes its Pinyin initial (e.g. 周 -> Z)
     * - Each ASCII word's first letter/digit contributes (e.g. "Goldberg Variations" -> "GV")
     */
    fun extractInitials(text: String): String = extractInitials(text, ::hanziFirstLetter)

    private inline fun extractInitials(text: String, initial: (Char) -> Char?): String {
        if (text.isBlank()) return ""
        val sb = StringBuilder(text.length)
        var inAsciiWord = false
        for (ch in text) {
            when {
                ch.isLetterOrDigit() && ch.code < 128 -> {
                    if (!inAsciiWord) {
                        sb.append(ch.uppercaseChar())
                        inAsciiWord = true
                    }
                }
                ch.code >= 0x4E00 && ch.code <= 0x9FFF -> {
                    inAsciiWord = false
                    initial(ch)?.let { sb.append(it) }
                }
                else -> {
                    inAsciiWord = false
                }
            }
        }
        return sb.toString()
    }

    private fun hanziFirstLetter(ch: Char): Char? {
        val cs = gb2312Charset ?: return null
        val bytes = ch.toString().toByteArray(cs)
        if (bytes.size < 2) return null
        val b0 = (bytes[0].toInt() and 0xFF) - 160
        val b1 = (bytes[1].toInt() and 0xFF) - 160
        val secPos = b0 * 100 + b1
        if (secPos < 1601 || secPos >= 5600) return null
        for (i in 0 until firstLetters.size) {
            if (secPos >= secPosValueList[i] && secPos < secPosValueList[i + 1]) {
                return firstLetters[i]
            }
        }
        return null
    }

    /**
     * Returns true if [query] matches [track] by:
     * 1) Case-insensitive substring on title / artist / album
     * 2) Chinese Pinyin initials or English word initials on title / artist / album
     */
    fun matches(track: AudioTrack, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return matches(track, q, q.uppercase(), ::extractInitials)
    }

    // One table per search, allocated only when needed. Each Hanzi is encoded at most once.
    internal class Query(private val q: String) {
        private val upper = q.uppercase()
        private val digitCount = upper.count { it in '0'..'9' }
        private var cache: CharArray? = null

        private fun initials(text: String): String {
            // Initials can only contain digits already present in the source.
            if (digitCount > 0 && text.count { it in '0'..'9' } < digitCount) return ""
            return extractInitials(text, ::cachedInitial)
        }

        private fun cachedInitial(ch: Char): Char? {
            val index = ch.code - 0x4E00
            val table = cache ?: CharArray(0xA000 - 0x4E00).also { cache = it }
            if (table[index].code == 0) table[index] = hanziFirstLetter(ch) ?: '-'
            return table[index].takeUnless { it == '-' }
        }

        fun matches(track: AudioTrack) = matches(track, q, upper, ::initials)
    }

    private inline fun matches(
        track: AudioTrack, q: String, upper: String, initials: (String) -> String
    ): Boolean =
        track.title.contains(q, ignoreCase = true) ||
            track.artist.contains(q, ignoreCase = true) ||
            track.album.contains(q, ignoreCase = true) ||
            initials(track.title).contains(upper) ||
            initials(track.artist).contains(upper) ||
            initials(track.album).contains(upper)
}
