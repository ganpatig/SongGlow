package dev.earshot.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class RealFftTest {
    @Test
    fun matchesTheTextbookTransform() {
        for (size in intArrayOf(8, 64, 2048)) {
            val random = Random(size)
            val input = FloatArray(size) { random.nextFloat() * 2 - 1 }
            val out = FloatArray(size / 2 + 1)
            RealFft(size).power(input, out)
            val bins = if (size > 64) listOf(0, 1, 2, 37, 511, 512, 513, 1000, 1023, 1024) else (0..size / 2).toList()
            for (k in bins) {
                var re = 0.0
                var im = 0.0
                for (n in 0 until size) {
                    val a = -2 * PI * k * n / size
                    re += input[n] * cos(a)
                    im += input[n] * sin(a)
                }
                assertEquals("size $size bin $k", re * re + im * im, out[k].toDouble(), 1e-3 * size)
            }
        }
    }
}
