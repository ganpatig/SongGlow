package dev.earshot.listen

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.earshot.BuildConfig
import dev.earshot.data.Library
import dev.earshot.data.Song
import dev.earshot.data.songKey
import dev.earshot.engine.CloudLookup
import dev.earshot.engine.CloudSong
import dev.earshot.engine.Fingerprint
import dev.earshot.engine.Fingerprinter
import dev.earshot.engine.LookupResult
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.log10
import kotlin.math.sqrt

/** What came out of one round of listening. */
sealed interface Round {
    /** Microphone time used, in milliseconds. */
    val micMs: Long
    val lookups: Int get() = 0

    data class Quiet(override val micMs: Long) : Round
    data class NoMusic(override val micMs: Long) : Round

    data class Named(
        override val micMs: Long,
        override val lookups: Int,
        val song: Song,
        /** Whether the phone knew it by itself. */
        val onDevice: Boolean,
        /** Position in the song when listening began, in seconds. */
        val offsetSeconds: Double,
        /** When listening began: [SystemClock.elapsedRealtime]. */
        val startedAt: Long,
        val print: Fingerprint,
    ) : Round

    /** Music, but no name for it. [print] is kept so it can be tried again later if [retryLater]. */
    data class Unnamed(
        override val micMs: Long,
        override val lookups: Int,
        val print: Fingerprint,
        val retryLater: Boolean,
        val busyForSeconds: Long?,
    ) : Round

    /** The microphone is being used by something else, or gives only silence. */
    data class NoMic(override val micMs: Long, val blocked: Boolean) : Round
    data class Cancelled(override val micMs: Long) : Round
}

/**
 * One round of listening, in stages that each stop as early as they can:
 *
 *  1. A third of a second: is there any sound at all?
 *  2. One or two seconds: is it music?
 *  3. Up to twelve seconds: which song? The phone looks for it among the pieces it has heard before and in the song
 *     packs. Others go to the lookup service as a fingerprint.
 *
 * Runs on the calling thread. Audio lives in memory only and is overwritten by the next round.
 */
class Recognizer(private val context: Context, private val library: Library, private val cloud: CloudLookup) {
    private val gate by lazy { MusicGate(context) }
    private val network: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "songglow-lookup").apply { isDaemon = true } }
    private val audio = FloatArray(RATE * MAX_SECONDS)
    private val printer = Fingerprinter()
    private val packs = PackEar(context, library.packs)
    private val quiet = QuietLevel()

    /**
     * @param searching someone asked for this, so skip the early exits and answer fast
     * @param mayAskCloud whether the fingerprint may be sent out right now
     * @param micAllowed asked all the time. Once it says no the microphone closes at once, and what was heard by then has to do
     * @param onLevel loudness 0..1 as it changes, for drawing
     */
    fun listen(
        searching: Boolean, mayAskCloud: () -> Boolean, cancelled: () -> Boolean, micAllowed: () -> Boolean = { true }, onLevel: (Float) -> Unit = {},
    ): Round {
        // Loading these the first time takes a moment, so have them ready before the microphone opens.
        if (!searching) gate
        packs.prepare()
        val mic = Microphone.open(context) ?: return Round.NoMic(0, blocked = false)
        val startedAt = SystemClock.elapsedRealtime()
        var lookup: Future<LookupResult>? = null
        var lookups = 0
        try {
            var have = 0
            fun hear(until: Int): Boolean {
                while (have < until) {
                    if (cancelled() || !micAllowed()) return false
                    val n = mic.read(audio, have, minOf(CHUNK, until - have))
                    if (n < 0) return false
                    if (searching) onLevel(((decibels(have, have + n) + mic.lift + 65f) / 50f).coerceIn(0f, 1f))
                    have += n
                }
                return true
            }
            fun stopped(): Round = if (cancelled() || !micAllowed()) Round.Cancelled(mic.openMs) else Round.NoMic(mic.openMs, blocked = false)

            // The first moments after the microphone opens carry clicks and ramp-up.
            if (!hear(WARM_UP)) return stopped()
            have = 0

            if (!searching) {
                if (!hear(FIRST_LOOK)) return stopped()
                var level = loudest(have)
                if (level < DEAD) {
                    // Some phones hand out pure silence while the microphone wakes up, so give it a second
                    // before deciding that it has been switched off.
                    if (!hear(RATE)) return stopped()
                    have = 0
                    if (!hear(FIRST_LOOK)) return stopped()
                    level = loudest(have)
                    if (level < DEAD) return Round.NoMic(mic.openMs, blocked = true)
                }
                level += mic.lift
                if (quiet.isQuiet(level)) return Round.Quiet(mic.openMs)
                if (!hear(MusicGate.WINDOW)) return stopped()
                // One second is enough when it is obvious. Otherwise take a second look: faint music comes and
                // goes, while talk, traffic and machines score close to zero every time.
                val before = SystemClock.elapsedRealtime()
                val first = gate.score(audio, 0)
                if (BuildConfig.DEBUG) Log.d("SongGlow", "sound ${level.toInt()} dB, music $first in ${SystemClock.elapsedRealtime() - before} ms, mic open ${mic.openMs} ms")
                if (first < SURE) {
                    if (!hear(MusicGate.WINDOW * 2)) return stopped()
                    if (maxOf(first, gate.score(audio, MusicGate.WINDOW)) < LIKELY) return Round.NoMusic(mic.openMs)
                }
            } else if (!hear(RATE)) return stopped()

            // Music. Analyse what is already here, then keep up as more arrives.
            val gain = (LOUDNESS / rms(0, have)).coerceIn(1f, MOST_GAIN)
            printer.reset()
            packs.start(rms(0, have))
            var analysed = 0
            var asked = 0
            var busy: Long? = null
            var failed = false
            var refused = false
            var doubtful: CloudSong? = null

            /** An uncertain answer needs a second one from a longer listen, and sound that is clearly music. */
            fun confirmed(song: CloudSong): Boolean {
                val before = doubtful
                doubtful = song
                return before != null && songKey(before.title, before.artist) == songKey(song.title, song.artist) &&
                    (0..have - MusicGate.WINDOW step MusicGate.WINDOW).maxOf { gate.score(audio, it) } >= SURE
            }

            fun settle(result: LookupResult): Round? {
                lookup = null
                when (result) {
                    is LookupResult.Found ->
                        if (result.certain || confirmed(result.song)) {
                            return Round.Named(mic.openMs, lookups, result.song.toSong(), false, result.song.offsetSeconds, startedAt, printer.fingerprint())
                        } else failed = false
                    LookupResult.NoMatch -> failed = false
                    is LookupResult.Busy -> { busy = result.retryAfterSeconds ?: DEFAULT_BUSY; failed = true }
                    is LookupResult.Failed -> failed = true
                }
                return null
            }

            /** The microphone had to close early. A few seconds are often enough for a name. */
            fun makeDo(): Round {
                val micMs = mic.openMs
                mic.close()
                if (have < ENOUGH) return Round.Cancelled(micMs)
                printer.add(audio, analysed, have - analysed, gain)
                val print = printer.fingerprint()
                (library.match(print) ?: packs.name(audio, have))?.let { return Round.Named(micMs, lookups, it.song, true, it.offsetSeconds, startedAt, print) }
                lookup?.let { settle(it.get())?.let { found -> return (found as Round.Named).copy(micMs = micMs) } }
                if (busy == null && mayAskCloud()) {
                    lookups++
                    settle(cloud.find(print))?.let { found -> return (found as Round.Named).copy(micMs = micMs) }
                }
                return Round.Cancelled(micMs)
            }

            for (step in if (searching) SEARCH_STEPS else AUTO_STEPS) {
                val until = (step * RATE).toInt()
                while (have < until) {
                    if (!hear(minOf(until, have + CHUNK * 2))) return if (cancelled() || micAllowed()) stopped() else makeDo()
                    lookup?.let { if (it.isDone) settle(it.get())?.let { found -> return found } }
                }
                printer.add(audio, analysed, have - analysed, gain)
                analysed = have
                val print = printer.fingerprint()

                (library.match(print) ?: if (step >= PACKS_FROM) packs.name(audio, have) else null)?.let {
                    return Round.Named(mic.openMs, lookups, it.song, true, it.offsetSeconds, startedAt, print)
                }
                lookup?.let { if (it.isDone) settle(it.get())?.let { found -> return found } }
                if (step >= (if (searching) 3f else 6f) && lookup == null && busy == null) {
                    if (mayAskCloud()) {
                        lookups++
                        asked = have
                        lookup = network.submit(Callable { cloud.find(print) })
                    } else refused = true
                }
            }
            if (mic.silenced) return Round.NoMic(mic.openMs, blocked = true)
            val micMs = mic.openMs
            mic.close()
            lookup?.let { settle(it.get())?.let { found -> return (found as Round.Named).copy(micMs = micMs) } }
            // A slow first answer can mean the full recording was never asked about.
            if (asked in 1 until have && busy == null && !cancelled() && mayAskCloud()) {
                lookups++
                settle(cloud.find(printer.fingerprint()))?.let { found -> return (found as Round.Named).copy(micMs = micMs) }
            }
            return Round.Unnamed(micMs, lookups, printer.fingerprint(), retryLater = failed || refused, busyForSeconds = busy)
        } finally {
            lookup?.cancel(true)
            mic.close()
        }
    }

    private fun rms(from: Int, until: Int): Float {
        var sum = 0.0
        for (i in from until until) sum += audio[i] * audio[i]
        return sqrt(sum / (until - from)).toFloat().coerceAtLeast(1e-7f)
    }

    private fun decibels(from: Int, until: Int) = 20f * log10(rms(from, until))

    /** The level of the loudest twentieth of a second so far, so a slow start cannot pass for a quiet room. */
    private fun loudest(have: Int): Float = (CHUNK..have step CHUNK).maxOf { decibels(it - CHUNK, it) }

    private companion object {
        const val RATE = Microphone.RATE
        const val MAX_SECONDS = 13
        const val CHUNK = RATE / 20
        const val WARM_UP = RATE / 8
        const val FIRST_LOOK = RATE * 35 / 100
        /** A working microphone is never this silent: it has been switched off. */
        const val DEAD = -118f
        const val SURE = 0.30f
        const val LIKELY = 0.08f
        const val LOUDNESS = 0.12f
        const val MOST_GAIN = 2000f
        /** The least sound worth looking a song up with. */
        const val ENOUGH = RATE * 3
        const val DEFAULT_BUSY = 120L
        /** Seconds heard at which to try putting a name to it. */
        val AUTO_STEPS = floatArrayOf(3f, 4.5f, 6.5f, 9f, 12f)
        val SEARCH_STEPS = floatArrayOf(2.5f, 3.5f, 5f, 7f, 9f, 12f)
        /** Less than this is hardly ever enough to tell one of tens of thousands of songs. */
        const val PACKS_FROM = 3.5f
    }
}

/** Learns how quiet the quietest rooms are on this phone, since every microphone has its own hiss. */
class QuietLevel {
    private var floor = -70f

    fun isQuiet(db: Float): Boolean {
        floor = if (db < floor) db else (floor + 0.01f).coerceAtMost(-58f)
        return db < (floor + 3f).coerceIn(-78f, -57f)
    }
}
