package dev.earshot.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.BitSet
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class SongIndexTest {
    @get:Rule val folder = TemporaryFolder()

    /** A made-up tune: random overlapping notes with a few harmonics, different for every seed. */
    private fun tune(seed: Int, seconds: Int): FloatArray {
        val random = Random(seed)
        val out = FloatArray(seconds * 16000)
        repeat(seconds * 9) {
            val start = random.nextInt(out.size)
            val hz = 220.0 * Math.pow(2.0, random.nextInt(36) / 12.0)
            val length = 3000 + random.nextInt(9000)
            for (h in 1..4) {
                val w = 2 * PI * hz * h / 16000
                val g = 0.12 / h
                for (i in 0 until minOf(length, out.size - start)) out[start + i] += (g * (1 - i.toDouble() / length) * sin(w * i)).toFloat()
            }
        }
        return out
    }

    private fun entries(vararg songs: Pair<Int, FloatArray>): LongArray =
        songs.map { (n, a) -> Landmarks.forLibrary(Fingerprinter.of(a), n) }.reduce { a, b -> a + b }.apply { sort() }

    @Test
    fun findsTheSongAndThePlaceInANoisyRoom() {
        val tunes = (0 until 12).map { it to tune(it + 1, 25) }
        val index = SongIndex.of(entries(*tunes.toTypedArray()))
        for ((n, audio) in tunes) {
            val heard = Room.hear(audio.copyOfRange(16000 * 8, 16000 * 16), snrDb = 6f, levelDb = -45f, seed = n)
            val match = index.match(Fingerprinter.of(heard, 0.12f / Room.rms(heard)))
            assertNotNull("song $n was missed", match)
            assertEquals(n, match!!.song)
            assertTrue("song $n placed at ${match.offsetSeconds}", abs(match.offsetSeconds - 8.0) < 0.15)
        }
    }

    @Test
    fun staysQuietAboutSongsItDoesNotHave() {
        val index = SongIndex.of(entries(*(0 until 12).map { it to tune(it + 1, 25) }.toTypedArray()))
        for (seed in 100 until 120) {
            assertNull("seed $seed was mistaken for a known song", index.match(Fingerprinter.of(tune(seed, 10))))
        }
    }

    @Test
    fun addsAndRemovesSongsOnDisk() {
        val file = folder.newFolder().resolve("songs.idx")
        val a = tune(1, 20); val b = tune(2, 20); val c = tune(3, 20)
        SongIndex.merge(null, BitSet(), entries(0 to a, 1 to b), file)
        val first = SongIndex.open(file)!!
        assertEquals(0, first.match(Fingerprinter.of(a.copyOfRange(0, 130000)))!!.song)

        val second = folder.newFolder().resolve("songs.idx")
        SongIndex.merge(first, BitSet().apply { set(0) }, entries(2 to c), second)
        val index = SongIndex.open(second)!!
        assertNull(index.match(Fingerprinter.of(a.copyOfRange(0, 130000))))
        assertEquals(1, index.match(Fingerprinter.of(b.copyOfRange(0, 130000)))!!.song)
        assertEquals(2, index.match(Fingerprinter.of(c.copyOfRange(0, 130000)))!!.song)
    }

    @Test
    fun aDamagedFileIsIgnored() {
        val file = folder.newFile()
        file.writeBytes(ByteArray(40) { 7 })
        assertNull(SongIndex.open(file))
        assertNull(SongIndex.open(folder.root.resolve("missing")))
    }

    @Test
    fun entriesKeepTheirParts() {
        val sorted = entries(5 to tune(9, 6), Landmarks.MAX_SONGS - 1 to tune(10, 6))
        assertArrayEquals(sorted.sortedArray(), sorted)
        assertEquals(setOf(5, Landmarks.MAX_SONGS - 1), sorted.map { Landmarks.songOf(it) }.toSet())
        assertTrue("times out of range", sorted.all { Landmarks.timeOf(it) in 0..750 })
    }

    private fun assertTrue(message: String, ok: Boolean) = org.junit.Assert.assertTrue(message, ok)
}
