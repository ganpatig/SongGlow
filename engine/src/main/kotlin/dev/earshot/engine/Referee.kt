package dev.earshot.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.ln

private const val INPUTS = 64
private const val HIDDEN = 12
private const val KEPT = 8
private const val MORE = 6
private const val LAST = 8

/**
 * Decides whether the song that fits best is really the one that is playing.
 *
 * Among over a hundred million places in the packs, some always fit by chance, and a held note or an endless loop makes
 * that look convincing: its items say the same again and again. The score alone cannot tell. A few little networks have
 * learned to, from songs that are in no pack, with and without the right one among the candidates. They see how well
 * every item fits, how well it could fit at best, and where the song changes. What they say is averaged, so that the odd
 * mistake of one does not count for much.
 */
class Referee private constructor(numbers: FloatArray) {
    private val voices = List(numbers.size / Voice.SIZE) { Voice(numbers, it * Voice.SIZE) }

    init { require(voices.isNotEmpty() && numbers.size == voices.size * Voice.SIZE) }

    /**
     * Gives each of the first [MOST] songs in [best] a number: the logarithm of how much more likely it is than that none
     * of them is playing.
     *
     * @param best the closest songs, best first
     * @param odds what the network said, as in [SongSearch.best]
     */
    fun judge(shelves: List<SongSearch.Shelf>, odds: FloatArray, moments: Int, best: List<SongSearch.Candidate>): FloatArray {
        val items = moments / SongSearch.PHASES
        // How much each moment would give if the song were what the network thinks, and how much at most.
        val hoped = FloatArray(moments * 16)
        val most = FloatArray(moments * 16)
        val inAll = FloatArray(SongSearch.PHASES)
        val e = FloatArray(4)
        for (m in 0 until items * SongSearch.PHASES) for (n in 0 until 16) {
            var top = Float.NEGATIVE_INFINITY
            for (v in 0 until 4) top = maxOf(top, odd(odds, m, n, v))
            var sum = 0f
            for (v in 0 until 4) { e[v] = exp(odd(odds, m, n, v) - top); sum += e[v] }
            var h = 0f
            for (v in 0 until 4) h += e[v] / sum * odd(odds, m, n, v)
            hoped[m * 16 + n] = h
            most[m * 16 + n] = top
            inAll[m % SongSearch.PHASES] += h
        }

        fun score(place: Int) = best[minOf(place, best.lastIndex)].score / SongSearch.SCALE
        val tenth = score(9)
        val hundredth = score(99)
        val x = FloatArray((items + 2) * INPUTS) // with an empty item on either side
        val more = FloatArray(MORE)
        return FloatArray(minOf(best.size, MOST)) { number ->
            val c = best[number]
            val pack = shelves[c.pack].pack
            val from = pack.start(c.song)
            val length = pack.start(c.song + 1) - from
            x.fill(0f)
            var there = 0
            for (i in 0 until items) {
                val k = c.at + i
                if (k !in 0 until length) continue
                there++
                val now = pack.item(from, length, k)
                // Counts as unchanged where the song begins. In front of it there is nothing, which reads as zeros.
                val before = if (i == 0) now else if (k == 0) 0 else pack.item(from, length, k - 1)
                val m = c.phase + i * SongSearch.PHASES
                for (n in 0 until 16) {
                    val v = now ushr (2 * n) and 3
                    val at = (i + 1) * INPUTS + n * 4
                    x[at] = odd(odds, m, n, v) / 2
                    x[at + 1] = hoped[m * 16 + n]
                    x[at + 2] = most[m * 16 + n]
                    x[at + 3] = if (v != (before ushr (2 * n) and 3)) 1f else 0f
                }
            }
            val score = c.score / SongSearch.SCALE
            more[0] = score / 50
            more[1] = (score - tenth) / 20
            more[2] = (tenth - hundredth) / 20
            more[3] = score / inAll[c.phase].coerceAtLeast(4f)
            more[4] = there / 20f
            more[5] = tenth / 50
            val first = maxOf(0, -c.at)
            var sum = 0f
            for (v in voices) sum += v.say(x, first, minOf(items, length - c.at), more)
            sum / voices.size
        }
    }

    private fun odd(odds: FloatArray, moment: Int, n: Int, v: Int) = odds[(moment * 16 + n) * 4 + v].coerceAtLeast(SongSearch.LEAST_ODDS)

    /** One of the networks. It looks at three items at a time, adds up what it finds, and then decides. */
    private class Voice(numbers: FloatArray, start: Int) {
        private val one = Layer(numbers, start, INPUTS * 3, HIDDEN)
        private val two = Layer(numbers, one.end, HIDDEN, KEPT)
        private val three = Layer(numbers, two.end, KEPT + MORE, LAST)
        private val last = Layer(numbers, three.end, LAST, 1)
        private val y = FloatArray(HIDDEN)
        private val z = FloatArray(KEPT)
        private val sums = FloatArray(KEPT + MORE)
        private val end = FloatArray(LAST)
        private val out = FloatArray(1)

        /** @param x all items, with an empty one in front. Only those from [first] until [until] are in the song */
        fun say(x: FloatArray, first: Int, until: Int, more: FloatArray): Float {
            sums.fill(0f)
            for (i in first until until) {
                one.give(x, i * INPUTS, y)
                rectify(y)
                two.give(y, 0, z)
                rectify(z)
                for (n in 0 until KEPT) sums[n] += z[n] / 8
            }
            more.copyInto(sums, KEPT)
            three.give(sums, 0, end)
            rectify(end)
            last.give(end, 0, out)
            return out[0]
        }

        private fun rectify(v: FloatArray) { for (i in v.indices) if (v[i] < 0) v[i] = 0f }

        companion object { const val SIZE = (INPUTS * 3 + 1) * HIDDEN + (HIDDEN + 1) * KEPT + (KEPT + MORE + 1) * LAST + LAST + 1 }
    }

    /** For each of its [size] results the weights of all [width] inputs, and then for each what is added. */
    private class Layer(private val numbers: FloatArray, private val start: Int, private val width: Int, private val size: Int) {
        private val offsets = start + width * size
        val end = offsets + size

        fun give(x: FloatArray, from: Int, out: FloatArray) {
            var w = start
            for (o in 0 until size) {
                var sum = numbers[offsets + o]
                for (i in 0 until width) sum += numbers[w++] * x[from + i]
                out[o] = sum
            }
        }
    }

    companion object {
        /** The closest songs it looks at. */
        const val MOST = 48

        /** The one that comes with the app. It is made by `training/referee.py`. */
        val trained: Referee by lazy {
            val bytes = checkNotNull(Referee::class.java.getResourceAsStream("/referee.bin")) { "referee.bin is missing" }.use { it.readBytes() }
            val numbers = FloatArray(bytes.size / 4)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(numbers)
            Referee(numbers)
        }

        /** How sure it is that the songs with the logarithms [these] are playing and none of [others]: again the logarithm of how much more likely. */
        fun sure(these: List<Float>, others: List<Float>): Float {
            val top = maxOf(0f, (these + others).max())
            fun sum(l: List<Float>) = l.sumOf { exp((it - top).toDouble()) }
            return (ln(sum(these)) - ln(sum(others) + exp(-top.toDouble()))).toFloat()
        }
    }
}
