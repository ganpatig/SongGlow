package dev.earshot.packs

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class TablesTest {
    @Test fun `reads the lines AcoustID publishes`() {
        val meta = Line.of("""{"id":405996655,"track":"Intro \"jam\" \u00e9\\","artist":"Bones: \"id\":7, Brigade","album":null,"created":"2026-11-12T00:00:04.82117+00:00"}""")
        assertEquals(405996655L, meta.number("id"))
        assertEquals("Intro \"jam\" é\\", meta.text("track"))
        assertEquals("Bones: \"id\":7, Brigade", meta.text("artist"))
        assertNull(meta.text("album")); assertNull(meta.text("genre")); assertNull(meta.number("created"))
        val print = Line.of("""{"id":1,"fingerprint":[250198458,-1,4294967295, 0],"length":199,"created":"x"}""")
        assertArrayEquals(intArrayOf(250198458, -1, -1, 0), print.numbers("fingerprint"))
        assertEquals(199L, print.number("length"))
    }

    @Test fun `lines survive being cut at any place`() {
        val text = (0 until 500).joinToString("\n") { """{"id":$it,"track":"${"x".repeat(it * 7 % 300)}"}""" }.toByteArray()
        // A stream that hands out a few bytes at a time.
        val drip = object : InputStream() {
            val s = ByteArrayInputStream(text)
            override fun read() = s.read()
            override fun read(b: ByteArray, off: Int, len: Int) = s.read(b, off, minOf(len, 13))
        }
        val ids = ArrayList<Long>()
        Tables.forEachLine(drip) { ids += it.number("id")!!; assertEquals((ids.last() * 7 % 300).toInt(), it.text("track")!!.length) }
        assertEquals((0L until 500L).toList(), ids)
    }
}
