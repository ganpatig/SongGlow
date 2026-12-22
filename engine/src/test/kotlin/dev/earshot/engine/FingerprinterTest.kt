package dev.earshot.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class FingerprinterTest {
    private fun notes(seconds: Int) = FloatArray(seconds * 16000) { i ->
        val hz = floatArrayOf(330f, 660f, 990f, 1760f, 2640f, 3960f)[(i / 8000) % 6]
        val fade = 1f - (i % 8000) / 8000f
        (0.5 * fade * sin(2 * PI * hz * i / 16000)).toFloat()
    }

    @Test
    fun findsPeaksAtTheRightPitchAndTime() {
        val print = Fingerprinter.of(notes(6))
        assertTrue("found ${print.peakCount} peaks", print.peakCount > 6)
        for (p in print.allPeaks()) {
            val hz = floatArrayOf(330f, 660f, 990f, 1760f, 2640f, 3960f)
            assertTrue("stray peak at ${p.hz} Hz", hz.any { abs(it - p.hz) < 25f })
        }
    }

    @Test
    fun feedingInPiecesGivesTheSameResult() {
        val audio = notes(5)
        val whole = Fingerprinter.of(audio)
        val pieces = Fingerprinter()
        var at = 0
        var size = 7
        while (at < audio.size) {
            val n = minOf(size, audio.size - at)
            pieces.add(audio, at, n)
            at += n
            size = size * 3 % 1601 + 1
        }
        assertArrayEquals(SignatureCodec.encode(whole), SignatureCodec.encode(pieces.fingerprint()))
        pieces.reset()
        pieces.add(audio)
        assertArrayEquals(SignatureCodec.encode(whole), SignatureCodec.encode(pieces.fingerprint()))
    }

    @Test
    fun signatureSurvivesARoundTrip() {
        // The long gap forces the "absolute position" escape in the format.
        val audio = notes(4) + FloatArray(16000 * 4) + notes(4)
        val print = Fingerprinter.of(audio)
        val back = SignatureCodec.decode(SignatureCodec.encode(print))
        assertEquals(print.samples, back.samples)
        assertEquals(print.peakCount, back.peakCount)
        print.allPeaks().zip(back.allPeaks()).forEach { (a, b) ->
            assertEquals(a.frame, b.frame); assertEquals(a.bin, b.bin); assertEquals(a.magnitude, b.magnitude)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun damagedSignatureIsRejected() {
        val bytes = SignatureCodec.encode(Fingerprinter.of(notes(3)))
        bytes[60] = (bytes[60] + 1).toByte()
        SignatureCodec.decode(bytes)
    }

    @Test
    fun silenceHasNoPeaks() = assertEquals(0, Fingerprinter.of(FloatArray(16000 * 3)).peakCount)
}
