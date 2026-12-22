package dev.earshot.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** The network only understands what looks exactly like the pictures it learned from. These numbers come from the training code. */
class SoundLookTest {
    /** Two tones on the move, over noise that is the same everywhere. */
    private val sound = run {
        var v = 12345L
        FloatArray(16000 * 5) {
            val t = it / 16000.0
            v = (v * 1103515245 + 12345) and 0x7fffffff
            (.3 * sin(2 * PI * (220 + 30 * sin(2 * PI * .7 * t)) * t) + .1 * sin(2 * PI * 1319 * t) * (1 + sin(2 * PI * 2 * t)) + .05 * (v / 1073741824.0 - 1)).toFloat()
        }
    }

    private val expected = mapOf(
        intArrayOf(0, 0) to floatArrayOf(0.0000f, 0.0000f, 0.0000f, 0.0000f, 0.0000f),
        intArrayOf(9, 3) to floatArrayOf(0.0000f, -0.2782f, 0.0000f, -0.6365f, 0.0000f),
        intArrayOf(9, 40) to floatArrayOf(0.0000f, -0.5398f, 0.0000f, -1.3792f, 0.0000f),
        intArrayOf(10, 0) to floatArrayOf(-1.1803f, -1.1678f, -1.5285f, -1.5140f, 1.0000f),
        intArrayOf(10, 1) to floatArrayOf(-0.9278f, -0.5888f, -1.3558f, -0.9630f, 1.0000f),
        intArrayOf(10, 55) to floatArrayOf(-0.4634f, 0.1802f, -1.3565f, -0.6108f, 1.0000f),
        intArrayOf(20, 30) to floatArrayOf(-0.2285f, -0.3447f, -0.7361f, -0.8707f, 1.0000f),
        intArrayOf(20, 58) to floatArrayOf(-0.5923f, -0.7360f, -1.6082f, -1.7748f, 1.0000f),
        intArrayOf(25, 62) to floatArrayOf(-0.5599f, -0.5276f, -1.4708f, -1.4334f, 1.0000f),
        intArrayOf(30, 100) to floatArrayOf(-0.5439f, -0.5542f, -0.1320f, -0.1438f, 1.0000f),
        intArrayOf(33, 140) to floatArrayOf(-0.4565f, -0.4807f, 0.0990f, 0.0709f, 1.0000f),
        intArrayOf(41, 167) to floatArrayOf(-0.4935f, -0.4873f, 0.0329f, 0.0401f, 1.0000f),
        intArrayOf(42, 20) to floatArrayOf(-0.1648f, 0.0000f, -0.5649f, 0.0000f, 1.0000f),
        intArrayOf(43, 20) to floatArrayOf(0.0000f, 0.0000f, 0.0000f, 0.0000f, 0.0000f),
    )

    @Test
    fun looksLikeWhatTheNetworkLearnedFrom() {
        val look = SoundLook()
        // As it arrives: a bit at a time. The last columns do not count, since the training code looked at 66 only.
        for (samples in 8000..16000 * 5 step 8000) look.hear(sound, samples, 1f)
        assertEquals(75, look.frames)
        look.reset()
        look.hear(sound, 5944 + (65 * SoundLook.STEP).toInt() + 1, 1f)
        assertEquals(66, look.frames)
        val picture = FloatArray(SoundLook.INPUT) { 9f }
        assertEquals(66 + 38, look.picture(picture))
        for ((place, five) in expected) {
            val at = (place[0] * SoundLook.BANDS + place[1]) * SoundLook.CHANNELS
            assertArrayEquals("column pair ${place[0]}, band ${place[1]}", five, picture.copyOfRange(at, at + 5), 0.003f)
        }
        assertEquals(0f, picture.last())
    }

    @Test
    fun countsColumns() {
        assertEquals(0, SoundLook.framesIn(5943))
        assertEquals(1, SoundLook.framesIn(5944))
        assertEquals(SoundLook.MOST_FRAMES, SoundLook.framesIn(16000 * 12))
    }
}
