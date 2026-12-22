package dev.earshot.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max

/**
 * One spectral peak.
 *
 * @property frame time, in steps of 128 samples (8 ms at 16 kHz)
 * @property magnitude log-scaled strength
 * @property bin frequency in 1/64ths of a 7.8125 Hz FFT bin
 */
class Peak(@JvmField val frame: Int, @JvmField val magnitude: Int, @JvmField val bin: Int) {
    val hz: Float get() = bin * (16000f / 2f / 1024f / 64f)
}

/** Spectral peaks of a stretch of 16 kHz mono audio, split into the four bands the lookup format uses. */
class Fingerprint(@JvmField val samples: Int, @JvmField val bands: Array<List<Peak>>) {
    val peakCount: Int get() = bands.sumOf { it.size }
    val durationMs: Long get() = samples * 1000L / Fingerprinter.SAMPLE_RATE

    /** Every peak in time order, for matching against the on-device library. */
    fun allPeaks(): List<Peak> = bands.flatMap { it }.sortedWith(compareBy({ it.frame }, { it.bin }))
}

/**
 * Turns 16 kHz mono audio into a constellation of spectral peaks. Audio can be fed in as it is
 * recorded, so by the time enough has been heard the analysis is already done.
 *
 * The peak-picking rules follow the open-source SongRec project (GPL-3.0), because the peaks have to
 * agree with the ones the lookup service was built from. Only peaks are kept: the audio cannot be
 * rebuilt from them.
 */
class Fingerprinter {
    private val fft = RealFft(FFT_SIZE)
    private val ring = FloatArray(FFT_SIZE)
    private var ringAt = 0
    private val windowed = FloatArray(FFT_SIZE)

    private val spectra = Array(HISTORY) { FloatArray(BINS) }
    private val spread = Array(HISTORY) { FloatArray(BINS) }
    private var frames = 0
    private var samples = 0

    private val pending = FloatArray(HOP)
    private var pendingCount = 0

    private val bands = Array(4) { ArrayList<Peak>() }

    fun reset() {
        ring.fill(0f)
        ringAt = 0
        for (s in spectra) s.fill(0f)
        for (s in spread) s.fill(0f)
        frames = 0
        samples = 0
        pendingCount = 0
        for (b in bands) b.clear()
    }

    /** Feeds audio in the range -1..1, multiplied by [gain]. */
    fun add(audio: FloatArray, offset: Int = 0, length: Int = audio.size - offset, gain: Float = 1f) {
        for (i in offset until offset + length) {
            // The reference works on 16-bit samples, so scale and clip to match.
            pending[pendingCount++] = (audio[i] * gain * 32767f).coerceIn(-32768f, 32767f)
            if (pendingCount == HOP) {
                pendingCount = 0
                step()
            }
        }
        samples += length
    }

    fun fingerprint(): Fingerprint = Fingerprint(samples, Array(4) { ArrayList(bands[it]) })

    private fun step() {
        System.arraycopy(pending, 0, ring, ringAt, HOP)
        ringAt = (ringAt + HOP) and (FFT_SIZE - 1)
        // Oldest sample first. The window is applied on the way through.
        val tail = FFT_SIZE - ringAt
        for (i in 0 until tail) windowed[i] = ring[ringAt + i] * WINDOW[i]
        for (i in tail until FFT_SIZE) windowed[i] = ring[i - tail] * WINDOW[i]

        val spectrum = spectra[frames and MASK]
        fft.power(windowed, spectrum)
        for (i in LOW until HIGH) spectrum[i] = max(spectrum[i] * SCALE, FLOOR)

        spreadPeaks(spectrum)
        frames++
        if (frames >= LAG) pickPeaks()
    }

    private fun spreadPeaks(spectrum: FloatArray) {
        val here = spread[frames and MASK]
        for (i in LOW until HIGH - 2) here[i] = max(spectrum[i], max(spectrum[i + 1], spectrum[i + 2]))
        // Let each frame's energy reach back over frames 1, 3 and 6 steps earlier.
        val a = spread[(frames - 1) and MASK]
        val b = spread[(frames - 3) and MASK]
        val c = spread[(frames - 6) and MASK]
        for (i in LOW until HIGH - 2) {
            val v = here[i]
            if (v > a[i]) a[i] = v
            if (v > b[i]) b[i] = v
            if (v > c[i]) c[i] = v
        }
    }

    private fun pickPeaks() {
        // `frames` already points one past the newest frame.
        val now = spectra[(frames - 46) and MASK]
        val near = spread[(frames - 49) and MASK]

        for (bin in LOW + 10 until HIGH - 12) {
            val v = now[bin]
            if (v < MIN_POWER || v < near[bin - 1]) continue

            var m = near[bin - 10]
            m = max(m, near[bin - 7]); m = max(m, near[bin - 4]); m = max(m, near[bin - 3])
            m = max(m, near[bin + 1]); m = max(m, near[bin + 2]); m = max(m, near[bin + 5])
            m = max(m, near[bin + 8])
            if (v <= m) continue

            var beaten = false
            for (offset in OTHER_FRAMES) {
                if (spread[(frames + offset) and MASK][bin - 1] >= v) { beaten = true; break }
            }
            if (beaten) continue

            val mid = logMagnitude(v)
            val before = logMagnitude(now[bin - 1])
            val after = logMagnitude(now[bin + 1])
            val curve = mid * 2f - before - after
            // A perfectly flat top has no refinement to offer.
            val shift = if (curve > 0f) ((after - before) * 32f / curve).toInt() else 0
            val fine = bin * 64 + shift

            val band = when ((fine * (16000f / 2f / 1024f / 64f)).toInt()) {
                in 250..519 -> 0
                in 520..1449 -> 1
                in 1450..3499 -> 2
                in 3500..5500 -> 3
                else -> continue
            }
            bands[band].add(Peak(frames - 46, mid.toInt(), fine))
        }
    }

    private fun logMagnitude(power: Float): Float =
        max(ln(power), 1f / 64f) * 1477.3f + 6144f

    companion object {
        const val SAMPLE_RATE = 16000
        const val HOP = 128
        const val FRAMES_PER_SECOND = SAMPLE_RATE / HOP
        private const val FFT_SIZE = 2048
        private const val BINS = FFT_SIZE / 2 + 1
        /** Bins worth working on: peaks are only kept from 250 to 5500 Hz (bins 32 to 704), plus neighbours. */
        private const val LOW = 20
        private const val HIGH = 720
        private const val HISTORY = 256
        private const val MASK = HISTORY - 1
        private const val LAG = 46
        private const val SCALE = 1f / (1 shl 17)
        private const val FLOOR = 1e-10f
        private const val MIN_POWER = 1f / 64f

        /** Frames, relative to the next one to be written, that a peak must also stand above. */
        private val OTHER_FRAMES =
            intArrayOf(-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249)

        /** Hann window of 2050 points with the two zero end points dropped. */
        private val WINDOW = FloatArray(FFT_SIZE) { (0.5 - 0.5 * cos(2.0 * PI * (it + 1) / 2049)).toFloat() }

        fun of(audio: FloatArray, gain: Float = 1f): Fingerprint =
            Fingerprinter().apply { add(audio, gain = gain) }.fingerprint()
    }
}
