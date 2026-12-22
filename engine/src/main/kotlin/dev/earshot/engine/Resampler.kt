package dev.earshot.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Changes the sample rate of mono audio fed in pieces, with a windowed-sinc filter that removes what
 * the new rate cannot carry.
 */
class Resampler(from: Int, to: Int) {
    private val ratio = from.toDouble() / to
    private val same = from == to
    private val cutoff = min(1.0, to.toDouble() / from) * 0.94
    private val reach = (TAPS / cutoff).toInt()
    /** The filter, sampled finely enough to pick the nearest point. */
    private val kernel = FloatArray((reach + 1) * FINE + 1) { i ->
        val x = i.toDouble() / FINE
        if (x >= reach) 0f else {
            val sinc = if (x == 0.0) 1.0 else sin(PI * x * cutoff) / (PI * x * cutoff)
            val window = 0.5 + 0.5 * cos(PI * x / reach)
            (cutoff * sinc * window).toFloat()
        }
    }
    private var held = FloatArray(reach)
    private var heldFrom = -reach.toLong()
    private var next = 0L

    fun process(input: FloatArray): FloatArray {
        if (same) return input
        val buffer = held + input
        val end = heldFrom + buffer.size
        var result = FloatArray((input.size / ratio).toInt() + 2)
        var n = 0
        while (true) {
            val at = next * ratio
            val middle = at.toLong()
            if (middle + reach + 1 >= end) break
            var sum = 0f
            for (k in middle - reach + 1..middle + reach) {
                val d = if (k > at) k - at else at - k
                sum += buffer[(k - heldFrom).toInt()] * kernel[(d * FINE + 0.5).toInt()]
            }
            if (n == result.size) result = result.copyOf(n * 2)
            result[n++] = sum
            next++
        }
        val keepFrom = (next * ratio).toLong() - reach
        val drop = (keepFrom - heldFrom).toInt().coerceIn(0, buffer.size)
        held = buffer.copyOfRange(drop, buffer.size)
        heldFrom += drop
        return result.copyOf(n)
    }

    private companion object {
        const val TAPS = 12
        const val FINE = 256
    }
}
