package com.auramusic.tv.core.data.search

import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.SourceType
import org.junit.Assert.*
import org.junit.Test
import kotlin.system.measureNanoTime

class TrackSearchTest {
    private val library = List(20000) {
        AudioTrack("$it", "usb", SourceType.LOCAL, "", "", "晴天 $it", "周杰伦", "Goldberg Variations", 150000)
    }

    private fun baseline(query: String) = if (query.isBlank()) library.take(40)
        else library.filter { PinyinInitials.matches(it, query) }.take(60)

    @Test fun identicalResultsAndOrdering() {
        for (q in listOf("", "  ", " zjl ", "GV", "周杰", "gold", "19999", "Q", "no match")) {
            assertEquals(baseline(q), searchLibrary(library, q))
        }
    }

    @Test fun compareCommonAndRareQueries() {
        for (q in listOf("ZJL", "19999")) {
            val expected = baseline(q)
            fun median(search: () -> List<AudioTrack>) = List(11) {
                measureNanoTime { assertEquals(expected, search()) }
            }.sorted()[5]
            repeat(3) { searchLibrary(library, q) }
            val old = median { baseline(q) }
            val new = median { searchLibrary(library, q) }
            println("20000 tracks q=$q old=$old ns new=$new ns")
        }
    }
}
