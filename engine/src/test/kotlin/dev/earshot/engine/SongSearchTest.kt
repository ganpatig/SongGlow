package dev.earshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.ln
import kotlin.random.Random

class SongSearchTest {
    @get:Rule val folder = TemporaryFolder()
    private val random = Random(11)

    /** Values at every half step, changing as slowly as real ones do. */
    private fun values(moments: Int): Array<IntArray> {
        val now = IntArray(16) { random.nextInt(4) }
        return Array(moments) { for (n in now.indices) if (random.nextInt(12) == 0) now[n] = random.nextInt(4); now.copyOf() }
    }

    private fun stored(values: Array<IntArray>) = IntArray(values.size / SongSearch.PHASES) { i ->
        values[i * SongSearch.PHASES].foldIndexed(0) { n, all, v -> all or (v shl (2 * n)) }
    }

    /** What a network that is right [sure] of the time would say about [moments] moments from [from] on. */
    private fun heard(values: Array<IntArray>, from: Int, moments: Int, sure: Double): FloatArray {
        val odds = FloatArray(moments * 64)
        for (m in 0 until moments) for (n in 0 until 16) {
            val true_ = values.getOrNull(from + m)?.get(n) ?: random.nextInt(4)
            val said = if (random.nextDouble() < sure) true_ else random.nextInt(4)
            for (v in 0 until 4) odds[(m * 16 + n) * 4 + v] = ln((if (v == said) sure else (1 - sure) / 3) / 0.25).toFloat()
        }
        return odds
    }

    private val sounds = List(300) { values(1900 + it) }
    private val pack by lazy {
        val file = folder.newFile("a.pack")
        PackWriter.write(sounds.mapIndexed { i, v -> PackWriter.Entry("Song $i", "Artist", 200, stored(v)) }, file)
        SongPack.open(file)!!
    }
    private val search = SongSearch(PlainScanner)
    private fun shelf(list: IntArray? = null) = listOf(SongSearch.Shelf(pack, list))
    private val moments = SoundLook.MOST_FRAMES + 2 * SoundLook.EDGE

    @Test
    fun findsTheSongAndThePlaceInIt() {
        for ((song, from) in listOf(0 to 0, 299 to 1200, 150 to 701, 42 to 333)) {
            val found = search.find(shelf(), heard(sounds[song], from, moments, 0.7), moments)!!
            assertEquals(song, found.song)
            assertEquals((from + 2 * SoundLook.EDGE) * SoundLook.STEP / 16000, found.offsetSeconds, 1e-6)
        }
    }

    @Test
    fun findsASongThatIsJustBeginningOrEnding() {
        assertEquals(7, search.find(shelf(), heard(sounds[7], -80, moments, 0.8), moments)?.song)
        assertEquals(8, search.find(shelf(), heard(sounds[8], 1908 - 150, moments, 0.8), moments)?.song)
    }

    @Test
    fun staysSilentAboutUnknownSongs() {
        repeat(5) { assertNull(search.find(shelf(), heard(values(400), 50, moments, 0.7), moments)) }
        assertNull(search.find(shelf(), heard(sounds[3], 100, moments, 0.7), 20))
        assertNull(search.find(emptyList(), heard(sounds[3], 100, moments, 0.7), moments))
    }

    @Test
    fun looksOnlyAtTheSongsOnTheList() {
        val odds = heard(sounds[42], 500, moments, 0.8)
        assertEquals(42, search.find(shelf(intArrayOf(1, 2, 42, 200) + IntArray(50) { 210 + it }), odds, moments)?.song)
        assertNull(search.find(shelf(IntArray(200) { it + 43 }), odds, moments))
    }

    @Test
    fun aTieGoesToTheBetterKnownSong() {
        val file = folder.newFile("b.pack")
        val twin = PackWriter.Entry("Twin", "Artist", 200, stored(sounds[42]))
        PackWriter.write(List(12) { if (it == 5 || it == 9) twin else PackWriter.Entry("Other $it", "Artist", 200, stored(values(1900))) }, file)
        val shelves = listOf(SongSearch.Shelf(SongPack.open(file)!!, null), SongSearch.Shelf(pack, null))
        val found = search.find(shelves, heard(sounds[42], 500, moments, 0.8), moments)!!
        assertEquals(0 to 5, found.pack to found.song)
        assertTrue(found.sure > SongSearch.NEEDED)
    }
}
