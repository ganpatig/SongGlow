package dev.earshot.engine

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import java.util.BitSet

/** A hit in the on-device library. */
data class LocalMatch(
    /** The song's number in the index. */
    val song: Int,
    /** Landmarks that agree on one alignment. */
    val score: Int,
    /** The next best song's score, for judging how clear the win is. */
    val runnerUp: Int,
    /** Where in the stored audio the sample began, in seconds. */
    val offsetSeconds: Double,
)

/**
 * The on-device song library: one sorted file of landmark entries, memory-mapped so it costs no heap
 * and the system can drop its pages whenever memory is short.
 */
class SongIndex private constructor(private val entries: LongBuffer, private val jump: IntArray) : Closeable {
    val size: Int get() = entries.limit()

    /** Finds the stored song that best explains [print], or null when nothing is convincing. */
    fun match(print: Fingerprint): LocalMatch? {
        if (size == 0 || print.peakCount < 12) return null
        // One long per hit: song, then how far the stored time is from the heard time.
        val hits = LongList(1024)
        Landmarks.forQuery(print) { pair, frame ->
            var i = firstOf(pair)
            while (i < entries.limit()) {
                val e = entries.get(i++)
                if (Landmarks.pairOf(e) != pair) break
                val shift = Landmarks.timeOf(e) - frame + SHIFT_BIAS
                hits.add((Landmarks.songOf(e).toLong() shl 44) or (shift.toLong() shl 20) or frame.toLong())
            }
        }
        if (hits.size < MIN_SCORE) return null
        hits.sort()

        var bestSong = -1
        var best = 0
        var bestShift = 0
        var second = 0
        var i = 0
        while (i < hits.size) {
            val song = (hits[i] ushr 44).toInt()
            var end = i
            while (end < hits.size && (hits[end] ushr 44).toInt() == song) end++
            // Slide a window over the alignments and keep the one most moments of the sample agree on.
            var top = 0
            var topShift = 0
            var lo = i
            for (hi in i until end) {
                val shift = shiftOf(hits[hi])
                while (shift - shiftOf(hits[lo]) > WINDOW) lo++
                if (hi - lo + 1 > top) {
                    val moments = distinctMoments(hits, lo, hi)
                    if (moments > top) { top = moments; topShift = shiftOf(hits[(lo + hi) / 2]) }
                }
            }
            if (top > best) { second = best; best = top; bestSong = song; bestShift = topShift } else if (top > second) second = top
            i = end
        }

        if (bestSong < 0) return null
        val guess = LocalMatch(bestSong, best, second, (bestShift - SHIFT_BIAS).toDouble() / Fingerprinter.FRAMES_PER_SECOND)
        return guess.takeIf { convincing(it, print) }
    }

    /**
     * Songs that are not in the library score 4 to 7 by pure chance, a little more the longer the sample.
     * Two songs that both clear the bar share a recording (an album and a single, say), so either will do.
     */
    private fun convincing(guess: LocalMatch, print: Fingerprint): Boolean {
        val seconds = print.samples.toFloat() / Fingerprinter.SAMPLE_RATE
        val needed = MIN_SCORE + ((seconds - 8) * 0.35f).toInt().coerceAtLeast(0)
        return guess.score >= needed && (guess.score >= guess.runnerUp * 1.6f || guess.runnerUp >= needed)
    }

    private fun distinctMoments(hits: LongList, lo: Int, hi: Int): Int {
        // Frames repeat when several pairs share a first peak. Count each moment once.
        val seen = HashSet<Int>((hi - lo + 1) * 2)
        for (k in lo..hi) seen.add((hits[k] and 0xfffff).toInt())
        return seen.size
    }

    private fun shiftOf(hit: Long): Int = ((hit ushr 20) and 0xffffff).toInt()

    private fun firstOf(pair: Int): Int {
        val bucket = pair ushr JUMP_SHIFT
        var lo = jump[bucket]
        var hi = jump[bucket + 1]
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (Landmarks.pairOf(entries.get(mid)) < pair) lo = mid + 1 else hi = mid
        }
        return lo
    }

    override fun close() = Unit // The mapping is released when the buffer is collected.

    companion object {
        private const val MAGIC = 0x45415231 // "EAR1"
        private const val HEADER = 16L
        private const val PAIR_BITS = 25
        private const val JUMP_BITS = 12
        private const val JUMP_SHIFT = PAIR_BITS - JUMP_BITS
        private const val SHIFT_BIAS = 1 shl 21
        /** Alignments within three steps (24 ms) count as the same. */
        private const val WINDOW = 3
        private const val MIN_SCORE = 9

        fun of(entries: LongArray): SongIndex = SongIndex(LongBuffer.wrap(entries), jumpTable(LongBuffer.wrap(entries)))

        fun open(file: File): SongIndex? {
            if (!file.exists() || file.length() < HEADER) return null
            return try {
                RandomAccessFile(file, "r").use { raf ->
                    if (raf.readInt() != MAGIC) return null
                    raf.readInt()
                    val count = raf.readLong()
                    if (count < 0 || count > Int.MAX_VALUE || raf.length() != HEADER + count * 8) return null
                    val map = raf.channel.map(FileChannel.MapMode.READ_ONLY, HEADER, count * 8).order(ByteOrder.BIG_ENDIAN).asLongBuffer()
                    SongIndex(map, jumpTable(map))
                }
            } catch (e: IOException) {
                null
            }
        }

        /** Where each group of pairs starts, so a lookup only searches a small slice. */
        private fun jumpTable(entries: LongBuffer): IntArray {
            val table = IntArray((1 shl JUMP_BITS) + 1)
            val n = entries.limit()
            var from = 0
            for (b in 1..(1 shl JUMP_BITS)) {
                val target = b shl JUMP_SHIFT
                var lo = from
                var hi = n
                // Gallop first: neighbouring groups are close together.
                var step = 64
                while (lo + step < n && Landmarks.pairOf(entries.get(lo + step)) < target) { lo += step; step *= 2 }
                hi = minOf(n, lo + step)
                while (lo < hi) {
                    val mid = (lo + hi) ushr 1
                    if (Landmarks.pairOf(entries.get(mid)) < target) lo = mid + 1 else hi = mid
                }
                table[b] = lo
                from = lo
            }
            table[1 shl JUMP_BITS] = n
            return table
        }

        /**
         * Writes [old] minus the songs in [drop], plus [add] (sorted entries), to [target]. Streams both
         * sides, so memory use stays flat however large the library grows. Replaces [target] in one step.
         */
        fun merge(old: SongIndex?, drop: BitSet, add: LongArray, target: File) {
            val temp = File(target.parentFile, target.name + ".new")
            var count = 0L
            DataOutputStream(BufferedOutputStream(temp.outputStream(), 1 shl 16)).use { out ->
                out.writeInt(MAGIC); out.writeInt(1); out.writeLong(0)
                val before = old?.entries
                val n = before?.limit() ?: 0
                var i = 0
                var j = 0
                while (i < n || j < add.size) {
                    if (i < n && drop.get(Landmarks.songOf(before!!.get(i)))) { i++; continue }
                    val v = if (j >= add.size || (i < n && before!!.get(i) <= add[j])) before!!.get(i++) else add[j++]
                    out.writeLong(v)
                    count++
                }
            }
            RandomAccessFile(temp, "rw").use { raf ->
                raf.seek(8)
                raf.write(ByteBuffer.allocate(8).putLong(count).array())
            }
            if (target.exists() && !target.delete()) throw IOException("could not replace ${target.name}")
            if (!temp.renameTo(target)) throw IOException("could not write ${target.name}")
        }
    }
}
