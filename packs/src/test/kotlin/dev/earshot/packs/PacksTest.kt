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
        val index = File(out, "index.json").readText()
        assertTrue(index, Regex(""""region":"US","songs":2,"file":"US-20261224.pack","size":\d+,"sha256":"[0-9a-f]{64}"""").containsMatchIn(index))
    }
}
