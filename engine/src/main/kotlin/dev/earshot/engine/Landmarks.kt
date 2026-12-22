package dev.earshot.engine

import kotlin.math.abs

/**
 * Pairs of nearby peaks, each squeezed into one number ("these two pitches, this far apart in time").
 * A pair survives noise and echo far better than the sound around it, and looking one up is a single
 * search in a sorted list.
 *
 * An entry is one Long: 25 bits of pair, 18 bits of song, 20 bits of time, so sorting entries groups
 * equal pairs together.
 */
object Landmarks {
    const val SONG_BITS = 18
    const val TIME_BITS = 20
    const val MAX_SONGS = 1 shl SONG_BITS
    private const val TIME_MASK = (1L shl TIME_BITS) - 1
    private const val SONG_MASK = (1L shl SONG_BITS) - 1
    private const val PAIR_SHIFT = SONG_BITS + TIME_BITS

    /*
     * Chosen by trying them on 1,849 songs played into a simulated echoing room. At about 7.7 KB per song,
     * four seconds with noise as loud as the music were named 118 times out of 120, eight seconds with noise
     * 8 dB louder 114 times, and none of 600 clips of songs that were not in the library got a name.
     */

    /** Peaks closer than this (24 ms) say little about the music. */
    private const val MIN_GAP = 3
    /** 0.6 seconds. */
    private const val MAX_GAP = 75
    /** 40 ms. */
    private const val GAP_STEP = 5f
    /** Two FFT bins, about 16 Hz. */
    private const val PITCH_STEP = 128f
    /** Widest pitch jump between the two peaks of a pair, in fine bins (about 1.6 kHz). */
    private const val MAX_JUMP = 200 * 64

    /** How many of the loudest peaks per second and band are kept, when storing a song and when asking. */
    private const val STORE_PEAKS = 5
    private const val ASK_PEAKS = 12
    /** Partners per peak. Asking tries far more, as noise puts extra peaks in between. */
    private const val STORE_FAN = 2
    private const val ASK_FAN = 20

    fun pairOf(entry: Long): Int = (entry ushr PAIR_SHIFT).toInt()
    fun songOf(entry: Long): Int = ((entry ushr TIME_BITS) and SONG_MASK).toInt()
    fun timeOf(entry: Long): Int = (entry and TIME_MASK).toInt()

    private fun key(p1: Int, p2: Int, gap: Int): Int = (p1 shl 16) or (p2 shl 7) or gap

    private fun entry(pair: Int, song: Int, time: Int): Long =
        (pair.toLong() shl PAIR_SHIFT) or (song.toLong() shl TIME_BITS) or (time.toLong() and TIME_MASK)

    /** Sorted entries for storing [print] as song number [song], with its times moved on by [frameOffset]. */
    fun forLibrary(print: Fingerprint, song: Int, frameOffset: Int = 0): LongArray {
        val peaks = strongest(print, STORE_PEAKS)
        val out = LongList(peaks.size * STORE_FAN)
        forEachPair(peaks, STORE_FAN) { a, b ->
            val pair = key(
                (a.bin / PITCH_STEP).toInt(),
                (b.bin / PITCH_STEP).toInt(),
                ((b.frame - a.frame) / GAP_STEP).toInt(),
            )
            out.add(entry(pair, song, (a.frame + frameOffset).coerceAtLeast(0)))
        }
        return out.toArray().apply { sort() }
    }

    /**
     * Calls [visit] with every (pair, time) worth looking up for [print]. Values that sit near the edge
     * of a rounding step are tried on both sides of it.
     */
    inline fun forQuery(print: Fingerprint, visit: (pair: Int, frame: Int) -> Unit) {
        val scratch = IntArray(8)
        forEachAskPair(strongest(print, askPeaks)) { a, b ->
            val n = probes(a, b, scratch)
            for (i in 0 until n) visit(scratch[i], a.frame)
        }
    }

    @PublishedApi
    internal inline fun forEachAskPair(peaks: List<Peak>, use: (Peak, Peak) -> Unit) = forEachPair(peaks, askFan, use)

    @PublishedApi
    internal val askFan get() = ASK_FAN

    @PublishedApi
    internal val askPeaks get() = ASK_PEAKS

    /** The [perSecond] loudest peaks of every second in each band, in time order. Loud ones survive a noisy room. */
    @PublishedApi
    internal fun strongest(print: Fingerprint, perSecond: Int): List<Peak> {
        val out = ArrayList<Peak>()
        for (band in print.bands) {
            var from = 0
            while (from < band.size) {
                val second = band[from].frame / Fingerprinter.FRAMES_PER_SECOND
                var until = from
                while (until < band.size && band[until].frame / Fingerprinter.FRAMES_PER_SECOND == second) until++
                if (until - from <= perSecond) out.addAll(band.subList(from, until))
                else out.addAll(band.subList(from, until).sortedByDescending { it.magnitude }.subList(0, perSecond))
                from = until
            }
        }
        out.sortWith(compareBy({ it.frame }, { it.bin }))
        return out
    }

    @PublishedApi
    internal fun probes(a: Peak, b: Peak, out: IntArray): Int {
        val x = a.bin / PITCH_STEP
        val y = b.bin / PITCH_STEP
        val z = (b.frame - a.frame) / GAP_STEP
        val x0 = x.toInt(); val y0 = y.toInt(); val z0 = z.toInt()
        val x1 = neighbour(x - x0); val y1 = neighbour(y - y0); val z1 = neighbour(z - z0)
        var n = 0
        for (i in 0..(if (x1 == 0) 0 else 1)) for (j in 0..(if (y1 == 0) 0 else 1)) for (k in 0..(if (z1 == 0) 0 else 1)) {
            val p = x0 + i * x1; val q = y0 + j * y1; val g = z0 + k * z1
            if (p >= 0 && q >= 0 && g >= 0) out[n++] = key(p, q, g)
        }
        return n
    }

    private fun neighbour(fraction: Float): Int = when {
        fraction < 0.3f -> -1
        fraction > 0.7f -> 1
        else -> 0
    }

    @PublishedApi
    internal inline fun forEachPair(peaks: List<Peak>, fan: Int, use: (Peak, Peak) -> Unit) {
        for (i in peaks.indices) {
            val a = peaks[i]
            var found = 0
            var j = i + 1
            while (j < peaks.size && found < fan) {
                val b = peaks[j++]
                val gap = b.frame - a.frame
                if (gap > maxGap) break
                if (gap < minGap || abs(b.bin - a.bin) > maxJump) continue
                use(a, b)
                found++
            }
        }
    }

    @PublishedApi internal val minGap get() = MIN_GAP
    @PublishedApi internal val maxGap get() = MAX_GAP
    @PublishedApi internal val maxJump get() = MAX_JUMP
}

/** A growable list of longs without boxing. */
class LongList(capacity: Int = 64) {
    private var data = LongArray(capacity.coerceAtLeast(16))
    var size = 0
        private set

    fun add(v: Long) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    operator fun get(i: Int): Long = data[i]
    fun sort() = java.util.Arrays.sort(data, 0, size)
    fun toArray(): LongArray = data.copyOf(size)
}
