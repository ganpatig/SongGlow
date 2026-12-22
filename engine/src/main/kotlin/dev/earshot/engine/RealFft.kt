package dev.earshot.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Real-input FFT of a fixed power-of-two [size], giving power (re² + im²) for bins 0..size/2.
 *
 * Runs a half-length complex FFT and untangles the result, which is about twice as fast as a plain
 * complex transform. Nothing is allocated per call: this runs ~1000 times per recognition.
 */
class RealFft(val size: Int) {
    private val half = size / 2
    private val re = FloatArray(half)
    private val im = FloatArray(half)
    private val bitReversed = IntArray(half)

    // Twiddles for the half-length transform, and for untangling the packed real input.
    private val cosHalf = FloatArray(half / 2)
    private val sinHalf = FloatArray(half / 2)
    private val cosFull = FloatArray(half / 2 + 1)
    private val sinFull = FloatArray(half / 2 + 1)

    init {
        require(size >= 8 && size and (size - 1) == 0) { "size must be a power of two" }
        val bits = Integer.numberOfTrailingZeros(half)
        for (i in 0 until half) bitReversed[i] = Integer.reverse(i) ushr (32 - bits)
        for (i in 0 until half / 2) {
            val a = -2.0 * PI * i / half
            cosHalf[i] = cos(a).toFloat()
            sinHalf[i] = sin(a).toFloat()
        }
        for (i in 0..half / 2) {
            val a = -2.0 * PI * i / size
            cosFull[i] = cos(a).toFloat()
            sinFull[i] = sin(a).toFloat()
        }
    }

    /** Writes size/2 + 1 power values into [out]. */
    fun power(input: FloatArray, out: FloatArray) {
        for (i in 0 until half) {
            val j = bitReversed[i]
            re[i] = input[2 * j]
            im[i] = input[2 * j + 1]
        }

        // First pass has trivial twiddles.
        var i = 0
        while (i < half) {
            val ar = re[i]; val ai = im[i]
            val br = re[i + 1]; val bi = im[i + 1]
            re[i] = ar + br; im[i] = ai + bi
            re[i + 1] = ar - br; im[i + 1] = ai - bi
            i += 2
        }

        var span = 2
        while (span < half) {
            val step = half / (span * 2)
            var start = 0
            while (start < half) {
                var t = 0
                for (k in start until start + span) {
                    val wr = cosHalf[t]
                    val wi = sinHalf[t]
                    val m = k + span
                    val xr = re[m] * wr - im[m] * wi
                    val xi = re[m] * wi + im[m] * wr
                    re[m] = re[k] - xr
                    im[m] = im[k] - xi
                    re[k] += xr
                    im[k] += xi
                    t += step
                }
                start += span * 2
            }
            span *= 2
        }

        // Untangle: the even samples went into re, the odd ones into im.
        val dc = re[0] + im[0]
        val nyquist = re[0] - im[0]
        out[0] = dc * dc
        out[half] = nyquist * nyquist
        for (k in 1..half / 2) {
            val m = half - k
            val evenRe = 0.5f * (re[k] + re[m])
            val evenIm = 0.5f * (im[k] - im[m])
            val oddRe = 0.5f * (im[k] + im[m])
            val oddIm = 0.5f * (re[m] - re[k])
            val wr = cosFull[k]
            val wi = sinFull[k]
            val tr = oddRe * wr - oddIm * wi
            val ti = oddRe * wi + oddIm * wr
            val ar = evenRe + tr
            val ai = evenIm + ti
            val br = evenRe - tr
            val bi = evenIm - ti
            out[k] = ar * ar + ai * ai
            out[m] = br * br + bi * bi
        }
    }
}
