package dev.earshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import kotlin.random.Random

class SongPackTest {
    @get:Rule val folder = TemporaryFolder()
    private val random = Random(5)
    private val songs = listOf(
        PackWriter.Entry("Über den Wolken", "Reinhard Mey", 227, IntArray(240) { random.nextInt() }),
        PackWriter.Entry("Tab\tin the title ", "Someone", null, IntArray(1) { 7 }),
        PackWriter.Entry("夜に駆ける", "YOASOBI", 261, IntArray(0)),
    )

    @Test
    fun givesBackWhatWasWritten() {
        val file = folder.newFile("a.pack")
        PackWriter.write(songs, file)
        val pack = SongPack.open(file)!!
        assertEquals(3, pack.songs)
        assertEquals(PackSong("Über den Wolken", "Reinhard Mey", 227_000), pack.song(0))
        assertEquals(PackSong("Tab in the title", "Someone", null), pack.song(1))
        assertEquals(PackSong("夜に駆ける", "YOASOBI", 261_000), pack.song(2))
        assertNull(pack.song(3))
        assertNull(pack.song(-1))
        assertEquals(listOf(0, 240, 241, 241), (0..3).map(pack::start))
        for ((n, s) in songs.withIndex()) {
            assertEquals(SongPack.keyOf(songKey(s.title, s.artist)), pack.key(n))
            for (i in s.items.indices) assertEquals(s.items[i], (0..3).fold(0) { v, r ->
                v or ((pack.data.get(pack.codes + pack.start(n) * 4 + r * s.items.size + i).toInt() and 255) shl (8 * r))
            })
        }
    }

    @Test
    fun turnsAcoustIdValuesIntoPlainNumbers() {
        // The first value sits in the top two bits. Gray code: 0 = 00, 1 = 01, 2 = 11, 3 = 10.
        assertEquals(1, SongPack.plain(0b01 shl 30))
        assertEquals(2, SongPack.plain(0b11 shl 30))
        assertEquals(3, SongPack.plain(0b10 shl 30))
        assertEquals(2 shl 30, SongPack.plain(0b11))
        assertEquals(listOf(0, 1), PackWriter.thinned(intArrayOf(0, 5, 5, 5, 1 shl 30, 5)).toList())
    }

    @Test
    fun refusesDamagedFiles() {
        val file = folder.newFile("a.pack")
        PackWriter.write(songs, file)
        val good = file.readBytes()
        fun open(bytes: ByteArray) = SongPack.of(ByteBuffer.wrap(bytes))
        assertNotNull(open(good))
        assertNull(open(good.copyOf(good.size - 1)))
        assertNull(open(good.copyOf(40)))
        assertNull(open(ByteArray(0)))
        // Any other header has to be refused or be harmless: reading songs must never leave the file.
        repeat(20_000) {
            val bad = good.copyOf()
            repeat(1 + random.nextInt(3)) { bad[random.nextInt(if (random.nextBoolean()) 64 else bad.size)] = random.nextInt().toByte() }
            val pack = open(bad) ?: return@repeat
            for (n in -1..minOf(pack.songs, 5)) pack.song(n)
            if (pack.songs > 0) { pack.key(pack.songs - 1); pack.start(pack.songs) }
        }
    }
}
