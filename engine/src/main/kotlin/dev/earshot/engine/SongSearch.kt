package dev.earshot.engine

/** A song named from a pack. */
data class PackMatch(
    /** Which of the packs that were searched. */
    val pack: Int,
    val song: Int,
    /** How much more the sound fits this song than any song, as a natural logarithm. */
    val score: Float,
    /** How far it is ahead of what songs reach by chance. */
    val lead: Float,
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
 * are looked at closely.
 */
class SongSearch(private val scanner: Scanner) {
    /** A pack, and which of its songs to look at: those that no pack before it has. */
    class Shelf(val pack: SongPack, val list: IntArray?) { val songs: Int get() = list?.size ?: pack.songs }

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
    fun find(shelves: List<Shelf>, odds: FloatArray, moments: Int): PackMatch? = decide(best(shelves, odds, moments))

    class Candidate(val pack: Int, val song: Int, val score: Int, val at: Int, val phase: Int)

    companion object {
        /** Moments between two stored items. The recording can begin at any of them. */
        const val PHASES = 2 * SongPack.EVERY
        private const val LOOK_CLOSELY = 256
        /** A step in the tables is a quarter of a natural logarithm. */
        const val SCALE = 4f
        private const val LEAST_ODDS = -6f
        private const val PAIRS = 8

        /*
         * What songs reach by chance is best told by those just behind the leader: the tenth of tens of thousands. There
         * are rarely that many versions of one recording.
         */
        const val BY_CHANCE = 9
        var needed = 32f
        var neededLead = 16f

        fun decide(best: List<Candidate>): PackMatch? {
            val first = best.firstOrNull() ?: return null
            val lead = lead(best)
            if (first.score < needed * SCALE || lead < neededLead) return null
            return PackMatch(first.pack, first.song, first.score / SCALE, lead, offset(first))
        }

        fun lead(best: List<Candidate>): Float = (best[0].score - best[minOf(BY_CHANCE, best.lastIndex)].score) / SCALE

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
