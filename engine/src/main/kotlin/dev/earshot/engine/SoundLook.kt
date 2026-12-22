package dev.earshot.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Turns sound into the picture the network looks at: how loud it is in 168 narrow bands, a quarter tone each over
 * seven octaves, 16 times a second.
 *
 * Give it the sound as it arrives. The slow part, one large transform per column, is done only once for each.
 */
class SoundLook {
    private val fft = RealFft(FFT)
    private val window = FloatArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / (WINDOW - 1))).toFloat() }
    private val piece = FloatArray(FFT)
    private val power = FloatArray(FFT / 2 + 1)
    private val first = IntArray(BANDS)
    private val weights = Array(BANDS) { band(it) }
    private val loud = FloatArray(MOST_FRAMES * BANDS)

    /** Columns so far. */
    var frames = 0
        private set

    fun reset() { frames = 0 }

    /** Looks at whatever is new in the first [samples] of [audio], brought to a normal loudness by [gain]. */
    fun hear(audio: FloatArray, samples: Int, gain: Float) {
        while (frames < MOST_FRAMES) {
            val at = Math.round(frames * STEP).toInt()
            if (at + WINDOW > samples) return
            for (i in 0 until WINDOW) piece[i] = audio[at + i] * window[i] * gain
            fft.power(piece, power)
            for (b in 0 until BANDS) {
                val w = weights[b]
                var sum = 0f
                for (i in w.indices) sum += w[i] * power[first[b] + i]
                loud[frames * BANDS + b] = ln(sum + 1e-9f)
            }
            frames++
        }
    }

    /**
     * Fills [input] for the network: two columns at a time, with five numbers for each band. These are the loudness
     * against the whole recording for either column, the loudness against the band's own average for either column, and
     * 1 where there is sound. [EDGE] columns before and after are left empty, since the items reach out that far.
     *
     * Returns the number of moments it gives answers for.
     */
    fun picture(input: FloatArray): Int {
        val n = frames and 1.inv()
        input.fill(0f)
        if (n == 0) return 0
        val bandMean = DoubleArray(BANDS)
        for (t in 0 until n) for (b in 0 until BANDS) bandMean[b] += loud[t * BANDS + b].toDouble()
        val mean = bandMean.sum() / (n * BANDS)
        for (b in 0 until BANDS) bandMean[b] /= n.toDouble()
        var all = 0.0
        var own = 0.0
        for (t in 0 until n) for (b in 0 until BANDS) {
            val v = loud[t * BANDS + b]
            all += (v - mean) * (v - mean)
            own += (v - bandMean[b]) * (v - bandMean[b])
        }
        val spread = sqrt(all / (n * BANDS - 1)).coerceAtLeast(1e-3)
        val ownSpread = sqrt(own / (n * BANDS - 1)).coerceAtLeast(1e-3)

        // The empty margin is 19 columns, so the first pair is half margin and half sound.
        for (t in 0 until n) {
            val column = t + EDGE
            val pair = (column shr 1) * BANDS * CHANNELS
            val second = column and 1
            for (b in 0 until BANDS) {
                val v = loud[t * BANDS + b]
                val at = pair + b * CHANNELS
                input[at + second] = ((v - mean) / spread).toFloat()
                input[at + 2 + second] = ((v - bandMean[b]) / ownSpread).toFloat()
                if (second == 0) input[at + 4] = 1f
            }
        }
        return n + 2 * EDGE
    }

    /** A triangle from the band below to the band above, or the two nearest points where bands are finer than the transform. */
    private fun band(b: Int): FloatArray {
        fun pitch(i: Int) = LOWEST * 2.0.pow(i / 24.0)
        val low = pitch(b - 1); val mid = pitch(b); val high = pitch(b + 1)
        val step = Fingerprinter.SAMPLE_RATE.toDouble() / FFT
        val from = Math.ceil(low / step).toInt()
        val until = Math.floor(high / step).toInt()
        val w = DoubleArray(until - from + 1) { i -> val f = (from + i) * step; minOf((f - low) / (mid - low), (high - f) / (high - mid)).coerceAtLeast(0.0) }
        val sum = w.sum()
        if (sum >= 1) {
            first[b] = from
            return FloatArray(w.size) { (w[it] / sum).toFloat() }
        }
        val k = mid / step
        first[b] = k.toInt()
        return floatArrayOf((1 - (k - k.toInt())).toFloat(), (k - k.toInt()).toFloat())
    }

    companion object {
        const val BANDS = 168
        const val CHANNELS = 5
        private const val FFT = 8192
        private const val WINDOW = 5944
        private const val LOWEST = 43.0
        /** Half of the time between two of AcoustID's items, in samples. */
        const val STEP = 1365.0 / 2 / 11025 * Fingerprinter.SAMPLE_RATE
        /** An item is made from 39 columns of sound, so one that starts this many before the recording still has its middle in it. */
        const val EDGE = 19
        /** Twelve seconds. */
        const val MOST_FRAMES = 188
        /** Room for all of it, in pairs of columns. */
        const val PAIRS = (MOST_FRAMES + 2 * EDGE) / 2
        const val INPUT = PAIRS * BANDS * CHANNELS

        /** Columns that fit into [samples] of sound. */
        fun framesIn(samples: Int) = if (samples < WINDOW) 0 else ((samples - WINDOW) / STEP).toInt() + 1
    }
}
