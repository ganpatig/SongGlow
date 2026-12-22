package dev.earshot.engine

import kotlin.math.abs
import kotlin.math.ln

/** A song named from a pack. */
data class PackMatch(
    /** Which of the packs that were searched. */
    val pack: Int,
    val song: Int,
    /** How sure this is: the logarithm of how much more likely it is than anything else. */
    val sure: Float,
    /** Where in the song the sound began, in seconds. */
    val offsetSeconds: Double,
)

/** Compares sound with every song of a pack. The phone has a fast one in native code. */
interface Scanner {
    /**
     * @param list the songs to look at, or null for all of them
     * @param tables for every phase, every item of the sound and every pair of numbers: what each of the 16 combinations adds to the score
     * @param every how many items of a song lie between two items of the sound
     * @param top filled with song, score, place and phase of the best songs, best first
     * @return how many it found
     */
    fun scan(pack: SongPack, list: IntArray?, tables: ByteArray, phases: Int, items: Int, every: Int, top: IntArray): Int
}

/**
 * Finds the song that fits what the network heard.
 *
 * The network says for every moment how likely each value of each of the 16 numbers is. How well a place in a song fits
 * is then the sum of that over all of its items there. With tens of thousands of songs there are over a hundred
 * million places to try, so a first pass looks at every other item and every other phase only, and just the best songs
 * are looked at closely. In the end the [Referee] decides whether one of them is playing.
 */
class SongSearch(private val scanner: Scanner, private val referee: Referee = Referee.trained) {
    /**
     * A pack, and which of its songs to look at: those that no pack before it has.
     *
     * @param world whether it has the songs known all over the world, and not those of one country
     */
    class Shelf(val pack: SongPack, val list: IntArray?, private val world: Boolean = false) {
        val songs: Int get() = list?.size ?: pack.songs

        /**
         * How much more a song is played than songs are on average, as a logarithm. A chance match can be any song, but
         * what is playing is most likely well known, and packs begin with the best known. Follows the charts of the US.
         */
        internal fun played(song: Int): Float = if (world) ln(15_200f / (song + 710)) else ln(5_580f / (song + 470))
    }

    private val top = IntArray(4 * LOOK_CLOSELY)

    /**
     * @param odds for every moment, number and value: the logarithm of how likely the value is, against how common it is
     * @param moments how many there are. Two of them make up the time between two of AcoustID's items
     */
    fun best(shelves: List<Shelf>, odds: FloatArray, moments: Int): List<Candidate> {
        val items = moments / PHASES
        if (items < 4) return emptyList()
        val tables = tables(odds, items)
        val rough = rough(tables, items)
        val found = ArrayList<Candidate>(LOOK_CLOSELY)
        for ((n, shelf) in shelves.withIndex()) {
            val count = scanner.scan(shelf.pack, shelf.list, rough, PHASES / 2, items / 2, 2, top)
            for (i in 0 until count) found += Candidate(n, top[i * 4], top[i * 4 + 1], 0, 0)
        }
        found.sortByDescending { it.score }
        val close = found.take(LOOK_CLOSELY).groupBy { it.pack }.flatMap { (n, songs) ->
            val list = IntArray(songs.size) { songs[it].song }.apply { sort() }
            val count = scanner.scan(shelves[n].pack, list, tables, PHASES, items, 1, top)
            List(count) { Candidate(n, top[it * 4], top[it * 4 + 1], top[it * 4 + 2], top[it * 4 + 3]) }
        }
        return close.sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.pack }.thenBy { it.song })
    }

    /** The song that is playing, or null when nothing is convincing. */
    fun find(shelves: List<Shelf>, odds: FloatArray, moments: Int): PackMatch? {
        val best = best(shelves, odds, moments)
        if (best.isEmpty()) return null
        val said = referee.judge(shelves, odds, moments, best)
        for (n in said.indices) said[n] += PLAYED * shelves[best[n].pack].played(best[n].song)
        val top = said.indices.maxBy { said[it] }
        fun title(n: Int) = shelves[best[n].pack].pack.song(best[n].song)?.let { mainTitle(it.title) }
        // Several versions of one recording can be in the packs, even under different names. They share the vote, and the best
        // known one gives the name.
        val name = title(top) ?: return null
        val (versions, others) = said.indices.partition { it == top || said[it] > said[top] - FAR && (title(it) == name || sameRecording(shelves, best[top], best[it], moments / PHASES)) }
        val sure = Referee.sure(versions.map { said[it] }, others.map { said[it] })
        // The more songs there are, the more of them fit by chance.
        if (sure < NEEDED + ln(shelves.sumOf { it.songs } / USUAL_SONGS).coerceAtLeast(0f)) return null
        val c = versions.filter { said[it] > said[top] - CLOSE }.map { best[it] }.minWith(compareBy({ it.pack }, { it.song }))
        return PackMatch(c.pack, c.song, sure, offset(c))
    }

    /** Whether two songs are one recording. Then they are alike where they were found, and also before and after that. */
    private fun sameRecording(shelves: List<Shelf>, a: Candidate, b: Candidate, items: Int): Boolean {
        // Their items can lie up to a quarter of a second apart, and are less alike for it.
        val apart = a.phase - b.phase
        val shift = if (apart > PHASES / 2) 1 else if (apart < -PHASES / 2) -1 else 0
        val one = shelves[a.pack].pack
        val other = shelves[b.pack].pack
        val oneStart = one.start(a.song); val oneLength = one.start(a.song + 1) - oneStart
        val otherStart = other.start(b.song); val otherLength = other.start(b.song + 1) - otherStart
        var same = 0
        var all = 0
        for (i in -AROUND until items + AROUND) {
            val k = a.at + i
            val l = b.at + i + shift
            if (k !in 0 until oneLength || l !in 0 until otherLength) continue
            val d = one.item(oneStart, oneLength, k) xor other.item(otherStart, otherLength, l)
            same += 16 - Integer.bitCount((d or (d ushr 1)) and 0x55555555)
            all += 16
        }
        return all >= 16 * AROUND && same >= all * ALIKE[abs(apart - shift * PHASES)]
    }

    class Candidate(val pack: Int, val song: Int, val score: Int, val at: Int, val phase: Int)

    companion object {
        /** Moments between two stored items. The recording can begin at any of them. */
        const val PHASES = 2 * SongPack.EVERY
        private const val LOOK_CLOSELY = 256
        /** A step in the tables is a quarter of a natural logarithm. */
        const val SCALE = 4f
        /** Less than this is not believed, or a single mistake of the network could rule out the right song. */
        internal const val LEAST_ODDS = -6f
        private const val PAIRS = 8

        /** How sure the referee has to be. One in two thousand recordings of songs that are in no pack gets that far. */
        const val NEEDED = 2.75f
        private const val USUAL_SONGS = 70_000f
        /** How much of [Shelf.played] is believed. Not everything around someone is in the charts. */
        private const val PLAYED = 0.7f
        /** Versions this far behind no longer count, and among those this close the best known one is taken. */
        private const val FAR = 15f
        private const val CLOSE = 2f
        /** How many of the numbers are equal in two entries for one recording, by how far apart their items are. In other songs it is at most 0.58. */
        private val ALIKE = floatArrayOf(0.85f, 0.76f, 0.66f, 0.6f, 0.6f)
        /** How many items before and after the sound two entries are compared: twenty seconds. A steady tone alone is alike in many songs. */
        private const val AROUND = 40

        /** Item `at` of the song was heard at moment `phase`, and the first moment lies [2 × EDGE][SoundLook.EDGE] before the sound. */
        fun offset(c: Candidate): Double = (c.at * PHASES - c.phase + 2 * SoundLook.EDGE) * SoundLook.STEP / Fingerprinter.SAMPLE_RATE

        /** [phase][item][pair][combination of two values] */
        fun tables(odds: FloatArray, items: Int): ByteArray {
            val out = ByteArray(PHASES * items * PAIRS * 16)
            var o = 0
            for (phase in 0 until PHASES) for (i in 0 until items) {
                val m = (phase + i * PHASES) * 64
                for (p in 0 until PAIRS) {
                    val a = m + p * 8
                    for (v in 0 until 16) {
                        val sum = odds[a + (v and 3)].coerceAtLeast(LEAST_ODDS) + odds[a + 4 + (v shr 2)].coerceAtLeast(LEAST_ODDS)
                        out[o++] = Math.round(sum * SCALE).coerceIn(-128, 127).toByte()
                    }
                }
            }
            return out
        }

        /** Every other phase and every other item of [tables]. */
        private fun rough(tables: ByteArray, items: Int): ByteArray {
            val size = PAIRS * 16
            val out = ByteArray(PHASES / 2 * (items / 2) * size)
            var o = 0
            for (phase in 0 until PHASES step 2) for (i in 0 until items / 2) {
                val from = (phase * items + i * 2) * size
                tables.copyInto(out, o, from, from + size)
                o += size
            }
            return out
        }
    }
}

/** The plain way to scan, for tests and for checking the fast one against. */
object PlainScanner : Scanner {
    override fun scan(pack: SongPack, list: IntArray?, tables: ByteArray, phases: Int, items: Int, every: Int, top: IntArray): Int {
        val room = top.size / 4
        val best = ArrayList<IntArray>()
        for (n in 0 until (list?.size ?: pack.songs)) {
            val s = list?.get(n) ?: n
            val from = pack.start(s)
            val length = pack.start(s + 1) - from
            if (length == 0) continue
            val found = intArrayOf(s, Int.MIN_VALUE, 0, 0)
            val spare = length - ((items - 1) * every + 1)
            for (p in 0 until phases) for (at in minOf(spare, 0) - EDGE..maxOf(spare, 0) + EDGE) {
                var score = 0
                for (i in 0 until items) {
                    val k = at + i * every
                    if (k !in 0 until length) continue
                    var v = 0
                    val t = (p * items + i) * 128
                    for (r in 0 until 4) {
                        val b = pack.data.get(pack.codes + from * 4 + r * length + k).toInt() and 255
                        v = (v + tables[t + r * 32 + (b and 15)]).coerceIn(-128, 127)
                        v = (v + tables[t + r * 32 + 16 + (b shr 4)]).coerceIn(-128, 127)
                    }
                    score += v
                }
                if (score > found[1]) { found[1] = score; found[2] = at; found[3] = p }
            }
            if (best.size == room && found[1] <= best.last()[1]) continue
            if (best.size == room) best.removeAt(room - 1)
            var i = best.size
            while (i > 0 && best[i - 1][1] < found[1]) i--
            best.add(i, found)
        }
        best.forEachIndexed { i, b -> b.copyInto(top, i * 4) }
        return best.size
    }

    /** How many items the sound may start before the song, or end after it. */
    private const val EDGE = 16
}
