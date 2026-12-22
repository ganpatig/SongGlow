package dev.earshot.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ResamplerTest {
    private fun tone(hz: Double, rate: Int, seconds: Double) = FloatArray((rate * seconds).toInt()) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }

    @Test
    fun keepsWhatFitsAndRemovesWhatDoesNot() {
        val kept = Resampler(44100, 16000).process(tone(1000.0, 44100, 1.0))
        assertEquals(16000.0, kept.size.toDouble(), 40.0)
        val middle = kept.copyOfRange(4000, 12000)
        assertEquals(0.3535f, Room.rms(middle), 0.004f)
        val expected = tone(1000.0, 16000, 1.0)
        for (i in 4000 until 4200) assertEquals(expected[i], kept[i], 0.01f)
        // 10 kHz cannot exist at 16 kHz: without the filter it would come back as a false 6 kHz.
        assertTrue(Room.rms(Resampler(44100, 16000).process(tone(10000.0, 44100, 1.0)).copyOfRange(4000, 12000)) < 0.002f)
    }

    @Test
    fun piecesJoinWithoutSeams() {
        val audio = tone(740.0, 48000, 0.5)
        val whole = Resampler(48000, 16000).process(audio)
        val r = Resampler(48000, 16000)
        val parts = audio.toList().chunked(1021).flatMap { r.process(it.toFloatArray()).toList() }.toFloatArray()
        assertArrayEquals(whole, parts, 1e-6f)
    }
}
