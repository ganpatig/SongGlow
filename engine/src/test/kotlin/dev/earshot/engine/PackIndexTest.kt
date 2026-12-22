package dev.earshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PackIndexTest {
    private val sum = "ab".repeat(32)
    private fun entry(region: String = "US", songs: Any = 50_000, file: String = "US-20261222.pack", size: Any = 52_000_000, sha: String = sum) =
        """{"region":"$region","songs":$songs,"file":"$file","size":$size,"sha256":"$sha"}"""
    private fun parse(vararg entries: String) = PackIndex.parse("""{"version":${SongPack.VERSION},"packs":[${entries.joinToString(",")}]}""")

    @Test fun `reads what is on offer`() {
        assertEquals(
            listOf(PackOffer("US", 50_000, "US-20261222.pack", 52_000_000, sum), PackOffer("DE", 1, "DE-20270101.pack", 64, sum)),
            parse(entry(), entry("DE", 1, "DE-20270101.pack", 64), entry("US", 2)),
        )
    }

    @Test fun `leaves out anything odd`() {
        for (bad in listOf(
            entry(region = "WORLD", file = "WORLD-20261222.pack"), entry(region = "../"), entry(file = "../../databases/history.db"), entry(file = "US-20261222.pack/../x"),
            entry(file = "DE-20261222.pack"), entry(file = "US-20261222.pack\\n"), entry(file = ""), entry(size = -1), entry(size = 0), entry(size = 5_000_000_000), entry(size = "\"x\""),
            entry(songs = 0), entry(songs = 2_000_000), entry(sha = "ab"), entry(sha = sum.uppercase()), "null", "7", "[]", "{}",
        )) assertEquals(bad, emptyList<PackOffer>(), parse(bad))
        for (bad in listOf("", "x", "[]", "{}", """{"version":2,"packs":7}""", """{"version":99,"packs":[${entry()}]}""", """{"packs":[${entry()}]}""")) assertEquals(emptyList<PackOffer>(), PackIndex.parse(bad))
    }

    @Test fun `knows its own files`() {
        assertEquals("US", PackIndex.regionOf("US-20261222.pack"))
        for (other in listOf("US-20261222.pack.part", "index.json", "world.pack", "us-20261222.pack")) assertNull(other, PackIndex.regionOf(other))
    }

    @Test fun `every country gets the songs that suit it best`() {
        val offered = listOf("US", "GB", "DE", "MX", "AU")
        for ((country, region) in listOf("US" to "US", "AT" to "DE", "NZ" to "AU", "CO" to "MX", "SE" to "GB", "PT" to "US", "SG" to "US", "XX" to "US")) {
            assertEquals(country, region, PackIndex.nearest(country, offered))
        }
        assertNull(PackIndex.nearest("DE", emptyList()))
    }
}
