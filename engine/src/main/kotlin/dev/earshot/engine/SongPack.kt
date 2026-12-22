package dev.earshot.engine

import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.floor

/** What a pack knows about a song, apart from its sound. */
data class PackSong(
    val number: Int,
    val title: String,
    val artist: String,
    val album: String?,
    val year: String?,
    val genre: String?,
    val appleId: String?,
    val durationMs: Long?,
)

/** A hit in a pack. */
data class PackMatch(
    val song: Int,
    /** How many moments of the sample agree on one place in the song. */
    val score: Int,
    /** The score a sample of this length needs. Songs that are not in the pack stay below it. */
    val needed: Int,
    /** Where in the stored piece the sample began, in seconds. */
    val offsetSeconds: Double,
)

/**
 * Tens of thousands of songs in one read-only file, memory-mapped, so it costs no heap and the system can
 * drop its pages whenever memory is short.
 *
 * Like [SongIndex] it stores pairs of nearby peaks, but files them under much finer pitch and time steps.
 * With 70,000 songs a coarse pair fits thousands of places by chance. A fine one fits a handful, which keeps
 * both the wrong names and the work away. The price is that a pack cannot be changed on the phone.
 *
 * All numbers are little-endian. The file is made of:
 *
 *  1. sixteen integers: magic, version, songs, landmarks, then the byte offset of each part and the total size
 *  2. *names*: where each song's text starts, then the text itself, fields separated by tabs
 *  3. *keys*: sorted hashes of title and artist, for asking whether a song is in here
 *  4. *shelves*: where each kind of pair starts, in words. The top bit says that its counts take two bytes each
 *  5. *pairs*: for every shelf, how many pairs there are for each time gap, then the pairs, one word each:
 *     2 bits first pitch, 2 bits jump, 17 bits song, 11 bits time
 */
class SongPack private constructor(private val data: ByteBuffer, private val file: File?) : Closeable {
    val songs: Int = data.getInt(8)
    val landmarks: Int = data.getInt(12)
    private val names = data.getInt(16)
    private val keys = data.getInt(20)
    private val shelves = data.getInt(24)
    private val pairs = data.getInt(28)
    private val texts = names + (songs + 1) * 4

    fun song(number: Int): PackSong {
        val from = texts + data.getInt(names + number * 4)
        val until = texts + data.getInt(names + number * 4 + 4)
        val bytes = ByteArray(until - from)
        for (i in bytes.indices) bytes[i] = data.get(from + i)
        val parts = String(bytes, Charsets.UTF_8).split('\t')
        fun part(i: Int) = parts.getOrNull(i)?.ifEmpty { null }
        return PackSong(number, parts[0], parts.getOrElse(1) { "" }, part(2), part(3), part(4), part(5), part(6)?.toLongOrNull()?.times(1000))
    }

    /** Whether a song with this [keyOf] is in the pack. */
    fun has(key: Long): Boolean {
        var lo = 0
        var hi = songs
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val k = data.getLong(keys + mid * 8)
            if (k == key) return true
            if (k < key) lo = mid + 1 else hi = mid
        }
        return false
    }

    /** The key at place [i], in rising order. */
    fun key(i: Int): Long = data.getLong(keys + i * 8)

    /** Finds the song that best explains [print], or null when nothing is convincing. */
    fun match(print: Fingerprint): PackMatch? {
        if (songs == 0 || print.peakCount < 12) return null
        val hits = gather(print)
        val needed = needed(print)
        if (hits.size < needed) return null
        hits.sort()

        var best = 0
        var bestSong = -1
        var bestShift = 0
        var second = 0
        val moments = IntArray(64)
        var i = 0
        while (i < hits.size) {
            val song = (hits[i] ushr SONG_AT).toInt()
            var end = i
            while (end < hits.size && (hits[end] ushr SONG_AT).toInt() == song) end++
            if (end - i >= WORTH_A_LOOK) {
                // Slide a window over the alignments and keep the one that most moments of the sample agree on.
                var top = 0
                var topShift = 0
                var lo = i
                for (hi in i until end) {
                    val shift = shiftOf(hits[hi])
                    while (shift - shiftOf(hits[lo]) > WINDOW) lo++
                    if (hi - lo + 1 > top) {
                        val n = distinct(hits, lo, hi, moments)
                        if (n > top) { top = n; topShift = shiftOf(hits[(lo + hi) / 2]) }
                    }
                }
                if (top > best) { second = best; best = top; bestSong = song; bestShift = topShift } else if (top > second) second = top
            }
            i = end
        }
        // A near tie below the bar is chance. Above it, both share a recording, and the better known one comes first.
        if (bestSong < 0 || best < needed || (second < needed && best < second * CLEAR_WIN)) return null
        return PackMatch(bestSong, best, needed, (bestShift - SHIFT_BIAS) * TIME_STEP / Fingerprinter.FRAMES_PER_SECOND.toDouble())
    }

    /** One long per hit: song, then how far the stored time is from the heard time, then the heard time. */
    private fun gather(print: Fingerprint): LongList {
        val hits = LongList(4096)
        Landmarks.forEachPair(Landmarks.strongest(print, ASK_PEAKS), ASK_FAN) { a, b ->
            val gap = b.frame - a.frame
            val pitch = a.bin / 64f
            val jump = (b.bin - a.bin) / 64f + JUMP_ZERO
            val pLow = floor((pitch - PITCH_SLACK) / CELL).toInt().coerceAtLeast(0)
            val pHigh = floor((pitch + PITCH_SLACK) / CELL).toInt().coerceAtMost(PITCHES - 1)
            val jLow = floor((jump - JUMP_SLACK) / CELL).toInt().coerceAtLeast(0)
            val jHigh = floor((jump + JUMP_SLACK) / CELL).toInt().coerceAtMost(JUMPS - 1)
            for (p in pLow..pHigh) for (j in jLow..jHigh) {
                val shelf = shelves + (p * JUMPS + j) * 4
                val start = data.getInt(shelf)
                val at = pairs + (start and WHERE) * 4
                if (at == pairs + (data.getInt(shelf + 4) and WHERE) * 4) continue
                val wide = start < 0
                val low = maxOf(gap - GAP_SLACK, FIRST_GAP) - FIRST_GAP
                val high = minOf(gap + GAP_SLACK, LAST_GAP) - FIRST_GAP
                var skip = 0
                var n = 0
                if (wide) {
                    for (g in 0 until low) skip += data.getShort(at + g * 2).toInt() and 0xffff
                    for (g in low..high) n += data.getShort(at + g * 2).toInt() and 0xffff
                } else {
                    for (g in 0 until low) skip += data.get(at + g).toInt() and 0xff
                    for (g in low..high) n += data.get(at + g).toInt() and 0xff
                }
                if (n == 0) continue
                val rp = (pitch - p * CELL) * PARTS - 0.5f
                val rj = (jump - j * CELL) * PARTS - 0.5f
                var e = at + (if (wide) WIDE_HEAD else SLIM_HEAD) * 4 + skip * 4
                val until = e + n * 4
                val frame = a.frame / TIME_STEP
                while (e < until) {
                    val v = data.getInt(e)
                    e += 4
                    if (abs((v ushr 30) - rp) > PITCH_SLACK * PARTS || abs(((v ushr 28) and 3) - rj) > JUMP_SLACK * PARTS) continue
                    val shift = (v and TIME_MASK) - frame + SHIFT_BIAS
                    hits.add(((v ushr TIME_BITS) and SONG_MASK).toLong() shl SONG_AT or (shift.toLong() shl SHIFT_AT) or a.frame.toLong())
                }
            }
        }
        return hits
    }

    private fun needed(print: Fingerprint): Int {
        val seconds = print.samples.toFloat() / Fingerprinter.SAMPLE_RATE
        return LEAST + ((seconds - 3f) / 3f).toInt().coerceIn(0, 4)
    }

    /** Pairs that share a first moment say much the same, so each moment counts once. */
    private fun distinct(hits: LongList, lo: Int, hi: Int, seen: IntArray): Int {
        var n = 0
        for (k in lo..hi) {
            val moment = (hits[k] and FRAME_MASK).toInt()
            var known = false
            for (s in 0 until n) if (seen[s] == moment) { known = true; break }
            if (!known) { if (n == seen.size) return n; seen[n++] = moment }
        }
        return n
    }

    private fun shiftOf(hit: Long): Int = ((hit ushr SHIFT_AT) and SHIFT_MASK).toInt()

    override fun close() = Unit // The mapping is released when the buffer is collected.

    override fun toString() = "SongPack(${file?.name}, $songs songs)"

    companion object {
        const val MAGIC = 0x4b504753 // "SGPK"
        const val VERSION = 1
        const val MOST_SONGS = 1 shl 17
        internal const val HEAD = 64

        /** Pitch and jump are filed in steps of two FFT bins (16 Hz), with the half bin noted on each pair. */
        internal const val CELL = 2f
        internal const val PARTS = 2f
        internal const val PITCHES = 354
        internal const val JUMPS = 201
        internal const val JUMP_ZERO = 200f
        internal const val FIRST_GAP = 3
        internal const val LAST_GAP = 75
        internal const val GAPS = LAST_GAP - FIRST_GAP + 1
        internal const val SLIM_HEAD = (GAPS + 3) / 4
        internal const val WIDE_HEAD = (GAPS * 2 + 3) / 4
        internal const val WHERE = 0x7fffffff
        internal const val TIME_BITS = 11
        internal const val TIME_MASK = (1 shl TIME_BITS) - 1
        internal const val SONG_MASK = MOST_SONGS - 1
        /** Stored times are in steps of two frames (16 ms). */
        internal const val TIME_STEP = 2

        /*
         * Chosen by trying them on 68,000 songs and clips played into a simulated echoing room. Peaks move by
         * less than half a bin and two frames in most of them.
         */
        private const val PITCH_SLACK = 0.6f
        private const val JUMP_SLACK = 0.7f
        private const val GAP_SLACK = 2
        private const val ASK_PEAKS = 12
        private const val ASK_FAN = 20
        /** Alignments within two steps (32 ms) count as the same. */
        private const val WINDOW = 2
        private const val WORTH_A_LOOK = 4
        private const val LEAST = 7
        private const val CLEAR_WIN = 1.4f

        private const val SHIFT_BIAS = 1 shl 13
        private const val SHIFT_AT = 20
        private const val SHIFT_MASK = 0x3fffL
        private const val SONG_AT = 34
        private const val FRAME_MASK = 0xfffffL

        /** A steady 64-bit hash of a song's key, the same on the phone and where packs are made. */
        fun keyOf(key: String): Long {
            var h = -0x340d631b7bdddcdbL // FNV-1a
            for (b in key.toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
            return h
        }

        fun open(file: File): SongPack? = try {
            FileInputStream(file).use { open(it.channel, 0, file.length(), file) }
        } catch (_: IOException) { null }

        /** Opens a pack that lies uncompressed inside another file, such as the installed app. */
        fun open(channel: FileChannel, offset: Long, length: Long, file: File? = null): SongPack? {
            if (length < HEAD || length > Int.MAX_VALUE) return null
            val data = channel.map(FileChannel.MapMode.READ_ONLY, offset, length).order(ByteOrder.LITTLE_ENDIAN)
            if (data.getInt(0) != MAGIC || data.getInt(4) != VERSION || data.getInt(32) != length.toInt()) return null
            val songs = data.getInt(8)
            if (songs !in 0..MOST_SONGS) return null
            // The parts must follow one another inside the file.
            val names = data.getInt(16); val keys = data.getInt(20); val shelves = data.getInt(24); val pairs = data.getInt(28)
            if (names < HEAD || keys < names + (songs + 1L) * 4 || shelves < keys + songs * 8L || pairs < shelves + (PITCHES * JUMPS + 1L) * 4 || pairs > length) return null
            return SongPack(data, file)
        }
    }
}
