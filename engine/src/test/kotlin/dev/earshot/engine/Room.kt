package dev.earshot.engine

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/** Makes clean audio sound like a phone hearing it across a room. */
object Room {
    fun load(file: File): FloatArray {
        val b = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(b.remaining()).also { b.get(it) }
    }

    fun rms(a: FloatArray): Float = sqrt(a.fold(0.0) { s, v -> s + v * v } / a.size).toFloat()
    fun db(v: Float): Float = 20 * log10(v.coerceAtLeast(1e-9f))

    private fun onePole(a: FloatArray, hz: Float, high: Boolean): FloatArray {
        val k = (1 - exp(-2 * PI * hz / 16000)).toFloat()
        var low = 0f
        return FloatArray(a.size) { low += k * (a[it] - low); if (high) a[it] - low else low }
    }

    fun pink(n: Int, random: Random): FloatArray {
        val rows = FloatArray(12)
        var sum = 0f
        return FloatArray(n) { i ->
            val row = Integer.numberOfTrailingZeros(i + 1).coerceAtMost(11)
            sum -= rows[row]; rows[row] = random.nextFloat() * 2 - 1; sum += rows[row]
            sum / 12
        }
    }

    /**
     * @param snrDb music level over background noise
     * @param levelDb overall level the microphone records at (a quiet room across from a speaker is about -55)
     * @param rt60 how long echoes last, in seconds
     */
    fun hear(
        music: FloatArray, snrDb: Float, levelDb: Float, rt60: Float = 0.45f, seed: Int = 1,
        noise: FloatArray? = null, quantise: Boolean = true,
    ): FloatArray {
        val random = Random(seed)
        // A small speaker: little bass, soft top end.
        var a = onePole(onePole(music, 220f, true), 180f, true)
        a = onePole(a, 5500f, false)
        if (rt60 > 0) {
            // Sparse random reflections that die away exponentially.
            val echoes = 220
            val at = IntArray(echoes) { (random.nextFloat().pow(1.3f) * rt60 * 16000).toInt() + 40 }
            val gain = FloatArray(echoes) { (if (random.nextBoolean()) 1 else -1) * 0.16f * 10f.pow(-3f * at[it] / (rt60 * 16000)) }
            val wet = a.copyOf()
            for (e in 0 until echoes) { val d = at[e]; val g = gain[e]; for (i in d until a.size) wet[i] += g * a[i - d] }
            a = wet
        }
        val bg = noise?.let { n -> FloatArray(a.size) { n[(it + seed * 7919) % n.size] } } ?: pink(a.size, random)
        val scale = rms(a) / rms(bg).coerceAtLeast(1e-9f) * 10f.pow(-snrDb / 20)
        for (i in a.indices) a[i] += bg[i] * scale
        val g = 10f.pow(levelDb / 20) / rms(a)
        for (i in a.indices) {
            var v = (a[i] * g).coerceIn(-1f, 1f)
            if (quantise) v = Math.round(v * 32767f) / 32767f
            a[i] = v
        }
        return a
    }
}
