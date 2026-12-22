package dev.earshot.packs

import dev.earshot.engine.SongPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

class PacksTest {
    @get:Rule val folder = TemporaryFolder()

    private fun song(id: Int, vararg shares: Pair<String, Float>) = Wanted(id, "Song $id", "Artist", emptyList(), emptyList(), mapOf(*shares))

    @Test
    fun givesEveryCountryItsOwnSongsOnTopOfTheWorlds() {
        val songs = listOf(
            song(0, "us" to 9f, "de" to 9f), song(1, "us" to 8f, "de" to 1f), song(2, "us" to 1f, "de" to 3f), song(3, "us" to 2f), song(4, "us" to 3f), song(5, "de" to 5f),
        )
        val sounds = songs.filter { it.id != 0 }.associate { it.id to Sound(100 + it.id, IntArray(100) { n -> n * it.id }) } // nobody has the first
        val out = folder.newFolder()
        writePacks(songs, sounds, world = 1, each = 3, out, LocalDate.of(2026, 12, 24))
        fun titles(name: String) = SongPack.open(File(out, "$name-20261224.pack"))!!.let { p -> (0 until p.songs).map { p.song(it)!!.title } }
        assertEquals(listOf("Song 1"), titles("WORLD"))
        assertEquals(listOf("Song 4", "Song 3"), titles("US"))
        assertEquals(listOf("Song 5", "Song 2"), titles("DE"))
        assertEquals(105_000L, SongPack.open(File(out, "DE-20261224.pack"))!!.song(0)!!.durationMs)
        // Its charts know one more song only, so the rest comes from what is known everywhere.
        val more = folder.newFolder()
        writePacks(songs + song(6, "de" to 2f) + song(7, "us" to 0.1f), sounds + mapOf(6 to Sound(60, IntArray(100)), 7 to Sound(60, IntArray(100))), world = 1, each = 5, more, LocalDate.of(2026, 12, 24))
        assertEquals(listOf("Song 5", "Song 2", "Song 6", "Song 3"), SongPack.open(File(more, "DE-20261224.pack"))!!.let { p -> (0 until p.songs).map { p.song(it)!!.title } })
        val index = File(out, "index.json").readText()
        assertTrue(index, Regex(""""region":"US","songs":2,"file":"US-20261224.pack","size":\d+,"sha256":"[0-9a-f]{64}"""").containsMatchIn(index))
    }

    @Test
    fun aSongIsWorthItsPartOfWhatEachCountryPlays() {
        val worth = worth(listOf(song(0, "us" to 6f, "de" to 1f), song(1, "us" to 2f), song(2, "de" to 3f)))
        assertEquals(listOf(0.5, 0.125, 0.375), worth.map { it })
    }

    @Test
    fun readsTheFilesThatAddMostForTheirSize() {
        val prints = mapOf(
            "2020-01-01" to listOf(Print(1, 10, 1), Print(2, 11, 1)), "2020-01-02" to listOf(Print(1, 20, 3), Print(1, 21, 5), Print(3, 22, 1)),
            "2020-01-03" to listOf(Print(4, 30, 1)), "2020-01-04" to listOf(Print(5, 40, 9)), "2019-05-05" to listOf(Print(2, 1, 9)),
        )
        val sizes = mapOf("2020-01-01" to 1_000_000L, "2020-01-02" to 1_000_000L, "2020-01-03" to 90_000_000L, "2020-01-04" to 1_000_000L)
        val worth = mapOf(1 to 5.0, 2 to 1.0, 3 to 2.0, 4 to 4.0, 5 to 0.5)
        fun picked(most: Long, missing: MutableSet<Int>) = ArrayList<String>().also { l -> pickDays(prints, sizes, worth::getValue, missing, most) { d, p -> l += d.takeLast(2) + p.map { it.id } } }
        val missing = mutableSetOf(1, 2, 3, 4) // the fifth is there already
        assertEquals(listOf("02[21, 22]", "01[11]", "03[30]"), picked(1_000_000_000, missing))
        assertTrue(missing.isEmpty())
        assertEquals(listOf("02[21, 22]", "01[11]"), picked(50_000_000, mutableSetOf(1, 2, 3, 4)))
    }
}
