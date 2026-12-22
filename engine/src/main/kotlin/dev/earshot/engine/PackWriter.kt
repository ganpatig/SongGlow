package dev.earshot.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ln

/**
 * Makes [SongPack] files. Runs on a computer: the phone only reads them.
 *
 * Of all the pairs a song offers, only the most useful are kept: loud peaks survive a noisy room, and pairs
 * that few songs share say more. 20 a second come to about 2.3 KB for the 30 seconds that are stored.
 */
class PackWriter private constructor(private val common: FloatArray) {

    /** One song, best known first. [print] is called once, from any thread. */
    class Entry(val text: PackText, val print: () -> Fingerprint)

    class PackText(
        val title: String, val artist: String, val album: String? = null, val year: String? = null,
        val genre: String? = null, val appleId: String? = null, val seconds: Int? = null,
    ) {
        /** Tabs separate the fields, so they cannot be part of one. */
        fun line(): String = listOf(title, artist, album, year, genre, appleId, seconds?.toString())
            .joinToString("\t") { it.orEmpty().map { c -> if (c < ' ') ' ' else c }.joinToString("").take(200) }.trimEnd('\t')
    }

    fun write(songs: List<Entry>, target: File, threads: Int = Runtime.getRuntime().availableProcessors()) {
        require(songs.size <= SongPack.MOST_SONGS) { "${songs.size} songs are too many for one pack" }
        val pool = Executors.newFixedThreadPool(threads)
        val all = try {
            val parts = songs.mapIndexed { n, s -> pool.submit(Callable { choose(s.print(), n) }) }.map { it.get() }
            LongArray(parts.sumOf { it.size }).also { all -> var i = 0; for (p in parts) { p.copyInto(all, i); i += p.size } }
        } finally { pool.shutdown() }
        java.util.Arrays.parallelSort(all)

        val texts = songs.map { it.text.line().toByteArray(Charsets.UTF_8) }
        val keys = LongArray(songs.size) { SongPack.keyOf(songKey(songs[it].text.title, songs[it].text.artist)) }.apply { sort() }

        val temp = File(target.absoluteFile.parentFile, target.name + ".new")
        FileOutputStream(temp).use { file ->
            val out = Little(BufferedOutputStream(file, 1 shl 18))
            repeat(SongPack.HEAD / 4) { out.int(0) } // filled in at the end

            val names = out.at
            var t = 0
            for (b in texts) { out.int(t); t += b.size }
            out.int(t)
            for (b in texts) out.bytes(b)
            out.align(8)
            val keysAt = out.at
            for (k in keys) out.long(k)

            // How long is each shelf? Its counts take one byte each unless there are too many pairs.
            val shelves = SongPack.PITCHES * SongPack.JUMPS
            val from = IntArray(shelves + 1)
            var e = 0
            for (s in 0 until shelves) { from[s] = e; while (e < all.size && shelfOf(all[e]) == s) e++ }
            from[shelves] = e
            check(e == all.size) { "pairs out of range" }
            val counts = IntArray(SongPack.GAPS)
            fun count(s: Int): Boolean {
                counts.fill(0)
                for (i in from[s] until from[s + 1]) counts[gapOf(all[i])]++
                val most = counts.max()
                check(most <= 0xffff) { "$most pairs of one kind" }
                return most > 0xff
            }

            val shelvesAt = out.at
            var word = 0
            for (s in 0 until shelves) {
                val n = from[s + 1] - from[s]
                val wide = n > 0 && count(s)
                out.int(word or (if (wide) Int.MIN_VALUE else 0))
                if (n > 0) word += n + if (wide) SongPack.WIDE_HEAD else SongPack.SLIM_HEAD
            }
            out.int(word)
            val pairsAt = out.at
            for (s in 0 until shelves) {
                if (from[s + 1] == from[s]) continue
                if (count(s)) for (c in counts) out.short(c) else for (c in counts) out.byte(c)
                out.align(4)
                for (i in from[s] until from[s + 1]) out.int(wordOf(all[i]))
            }
            out.flush()

            val head = ByteBuffer.allocate(SongPack.HEAD).order(ByteOrder.LITTLE_ENDIAN)
            for (v in intArrayOf(SongPack.MAGIC, SongPack.VERSION, songs.size, all.size, names, keysAt, shelvesAt, pairsAt, out.at)) head.putInt(v)
            head.rewind()
            file.channel.write(head, 0)
        }
        if (target.exists() && !target.delete()) throw IOException("could not replace ${target.name}")
        if (!temp.renameTo(target)) throw IOException("could not write ${target.name}")
    }

    /** The pairs worth keeping for song number [song], packed so that sorting them gives the order in the file. */
    private fun choose(print: Fingerprint, song: Int): LongArray {
        val out = LongList(800)
        for (second in candidates(print).groupBy { it.time / Fingerprinter.FRAMES_PER_SECOND }.values) {
            for (c in second) c.worth = c.loud - COMMON_COST * ln(1f + common[coarse(c)])
            val used = HashMap<Int, Int>()
            var n = 0
            for (c in second.sortedByDescending { it.worth }) {
                if (n == PER_SECOND) break
                val times = used[c.first] ?: 0
                if (times == MOST_PER_PEAK) continue
                used[c.first] = times + 1
                n++
                out.add(c.pack(song))
            }
        }
        return out.toArray()
    }

    private class Candidate(val shelf: Int, val gap: Int, val rp: Int, val rj: Int, val time: Int, val first: Int, val loud: Float) {
        var worth = 0f

        // shelf 17 bits, gap 7, song 17, time 11, then the half bins.
        fun pack(song: Int): Long = (shelf.toLong() shl 39) or (gap.toLong() shl 32) or (song.toLong() shl 15) or
            ((time / SongPack.TIME_STEP).coerceAtMost(SongPack.TIME_MASK).toLong() shl 4) or (rp.toLong() shl 2) or rj.toLong()
    }

    companion object {
        private const val STORE_PEAKS = 5
        private const val PARTNERS = 8
        private const val PER_SECOND = 20
        private const val MOST_PER_PEAK = 3
        private const val COMMON_COST = 1f
        private const val GAP_GROUPS = 10

        private fun shelfOf(v: Long) = (v ushr 39).toInt()
        private fun gapOf(v: Long) = ((v ushr 32) and 0x7f).toInt()
        private fun wordOf(v: Long): Int {
            val song = ((v ushr 15) and SongPack.SONG_MASK.toLong()).toInt()
            val time = ((v ushr 4) and SongPack.TIME_MASK.toLong()).toInt()
            return ((v and 15).toInt() shl 28) or (song shl SongPack.TIME_BITS) or time
        }

        private fun coarse(c: Candidate) = c.shelf * GAP_GROUPS + c.gap / 8

        /** Learns from a [sample] of songs which kinds of pairs are common in music. */
        fun knowing(sample: List<Fingerprint>): PackWriter {
            val seen = FloatArray(SongPack.PITCHES * SongPack.JUMPS * GAP_GROUPS)
            for (p in sample) for (c in candidates(p)) seen[coarse(c)]++
            val typical = seen.filter { it > 0 }.average().toFloat()
            for (i in seen.indices) seen[i] /= typical
            return PackWriter(seen)
        }

        private fun candidates(print: Fingerprint): List<Candidate> {
            val peaks = Landmarks.strongest(print, STORE_PEAKS)
            // How loud each peak is within its second: 0 is the loudest, just under 1 the faintest.
            val rank = FloatArray(peaks.size)
            for (group in peaks.indices.groupBy { peaks[it].frame / Fingerprinter.FRAMES_PER_SECOND }.values) {
                group.sortedByDescending { peaks[it].magnitude }.forEachIndexed { r, i -> rank[i] = r / group.size.toFloat() }
            }
            val out = ArrayList<Candidate>(peaks.size * PARTNERS)
            for (i in peaks.indices) {
                var n = 0
                var j = i
                while (++j < peaks.size && n < PARTNERS) {
                    val a = peaks[i]
                    val b = peaks[j]
                    val gap = b.frame - a.frame
                    if (gap > SongPack.LAST_GAP) break
                    val jump = (b.bin - a.bin) / 64f + SongPack.JUMP_ZERO
                    if (gap < SongPack.FIRST_GAP || abs(b.bin - a.bin) > Landmarks.maxJump || jump < 0) continue
                    n++
                    val pitch = a.bin / 64f
                    val p = (pitch / SongPack.CELL).toInt()
                    val q = (jump / SongPack.CELL).toInt()
                    if (p >= SongPack.PITCHES || q >= SongPack.JUMPS) continue
                    out += Candidate(
                        p * SongPack.JUMPS + q, gap - SongPack.FIRST_GAP,
                        ((pitch - p * SongPack.CELL) * SongPack.PARTS).toInt(), ((jump - q * SongPack.CELL) * SongPack.PARTS).toInt(),
                        a.frame.coerceAtLeast(0), i, -(rank[i] + rank[j]),
                    )
                }
            }
            return out
        }
    }

    /** Writes little-endian numbers and knows where it is. */
    private class Little(private val out: BufferedOutputStream) {
        var at = 0
            private set
        fun byte(v: Int) { out.write(v); at++; check(at > 0) { "the pack is over 2 GB" } }
        fun short(v: Int) { byte(v); byte(v ushr 8) }
        fun int(v: Int) { byte(v); byte(v ushr 8); byte(v ushr 16); byte(v ushr 24) }
        fun long(v: Long) { int(v.toInt()); int((v ushr 32).toInt()) }
        fun bytes(b: ByteArray) { out.write(b); at += b.size }
        fun align(to: Int) { while (at % to != 0) byte(0) }
        fun flush() = out.flush()
    }
}

/** The same song from different sources gets the same key. */
fun songKey(title: String, artist: String): String {
    fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    return plain(title) + "|" + plain(artist)
}
