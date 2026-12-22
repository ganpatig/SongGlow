package dev.earshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.ln

class RefereeTest {
    @get:Rule val folder = TemporaryFolder()

    /** Made-up sound and songs that look the same in `training/referee.py`, which wrote down what comes out. */
    @Test
    fun saysTheSameAsWhereItWasTrained() {
        var x = 7L
        fun next(): Int { x = (x * 1103515245 + 12345) and 0x7fffffff; return (x shr 16).toInt() }
        val items = 17
        val odds = FloatArray(items * SongSearch.PHASES * 64) { next() % 1024 / 1023f * 8 - 6.5f }
        val songs = List(3) { PackWriter.Entry("Song $it", "Artist", 20, IntArray(40) { next() or (next() shl 16) }) }
        val file = folder.newFile("a.pack")
        PackWriter.write(songs, file)
        val best = listOf(SongSearch.Candidate(0, 0, 500, 3, 2), SongSearch.Candidate(0, 1, 330, -6, 7), SongSearch.Candidate(0, 2, 90, 30, 0))
        val said = Referee.trained.judge(listOf(SongSearch.Shelf(SongPack.open(file)!!, null)), odds, items * SongSearch.PHASES, best)
        val expected = javaClass.getResource("/referee.txt")!!.readText().trim().split(' ').map { it.toFloat() }
        assertEquals(expected.size, said.size)
        for (i in expected.indices) assertEquals(expected[i], said[i], 2e-3f)
    }

    @Test
    fun severalVersionsShareTheVote() {
        assertEquals(5f, Referee.sure(listOf(5f), emptyList()), 1e-4f)
        assertEquals(5f + ln(2f), Referee.sure(listOf(5f, 5f), emptyList()), 1e-4f)
        assertEquals(0f, Referee.sure(listOf(15f), listOf(15f)), 1e-3f)
        assertEquals(-3f, Referee.sure(listOf(-3f), emptyList()), 1e-4f)
        assertTrue(Referee.sure(listOf(60f), listOf(-90f)) > 50)
    }
}
