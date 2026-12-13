package com.auramusic.tv.core.audio.datasource

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

class WebDavRangeTest {
    @Test fun fullResponseHonorsOffsetAndLength() {
        val stream = byteArrayOf(0, 1, 2, 3).inputStream()
        assertEquals(1L, prepareWebDavRange(stream, 2, 4, 1))
        assertEquals(2, stream.read())
    }

    @Test fun partialAndUnknownLength() {
        val stream = object : ByteArrayInputStream(byteArrayOf(0, 1, 2)) {
            override fun skip(n: Long) = 0L
        }
        assertEquals(3, prepareWebDavRange(stream, 0, 3, 4))
        assertEquals(-1, prepareWebDavRange(stream, 2, -1, -1))
        assertEquals(2, stream.read())
    }

    @Test(expected = IOException::class)
    fun truncatedResponse() {
        prepareWebDavRange(byteArrayOf(1).inputStream(), 2, -1, 1)
    }
}
