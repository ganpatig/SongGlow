package dev.earshot.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Makes [SongPack] files. Runs on a computer: the phone only reads them. */
object PackWriter {
    /** One song. [items] are AcoustID's values, thinned out to every [SongPack.EVERY]th and put through [SongPack.plain]. */
    class Entry(val title: String, val artist: String, val seconds: Int?, val items: IntArray) {
        /** Tabs separate the fields, so they cannot be part of one. */
        internal fun line() = listOfNotNull(clean(title), clean(artist), seconds?.toString()).joinToString("\t").toByteArray(Charsets.UTF_8)
        private fun clean(s: String) = s.map { if (it < ' ') ' ' else it }.joinToString("").trim().take(150)
    }

    fun thinned(raw: IntArray) = IntArray((raw.size + SongPack.EVERY - 1) / SongPack.EVERY) { SongPack.plain(raw[it * SongPack.EVERY]) }

    /** Writes [songs], best known first. */
    fun write(songs: List<Entry>, target: File) {
        require(songs.size <= SongPack.MOST_SONGS) { "${songs.size} songs are too many for one pack" }
        val temp = File(target.absoluteFile.parentFile, target.name + ".new")
        FileOutputStream(temp).use { file ->
            val out = Little(BufferedOutputStream(file, 1 shl 18))
            repeat(SongPack.HEAD / 4) { out.int(0) } // filled in at the end

            val starts = out.at
            var n = 0
            for (s in songs) { out.int(n); n += s.items.size }
            out.int(n)
            val codes = out.at
            for (s in songs) for (shift in 0..24 step 8) for (v in s.items) out.byte(v ushr shift)

            val names = out.at
            val texts = songs.map { it.line() }
            var t = 0
            for (b in texts) { out.int(t); t += b.size }
            out.int(t)
            for (b in texts) out.bytes(b)
            out.align(8)
            val keys = out.at
            for (s in songs) out.long(SongPack.keyOf(songKey(s.title, s.artist)))
            out.flush()

            val head = ByteBuffer.allocate(SongPack.HEAD).order(ByteOrder.LITTLE_ENDIAN)
            for (v in intArrayOf(SongPack.MAGIC, SongPack.VERSION, songs.size, n, starts, codes, names, keys, out.at)) head.putInt(v)
            head.rewind()
            file.channel.write(head, 0)
        }
        if (target.exists() && !target.delete()) throw IOException("could not replace ${target.name}")
        if (!temp.renameTo(target)) throw IOException("could not write ${target.name}")
    }

    /** Writes little-endian numbers and knows where it is. */
    private class Little(private val out: BufferedOutputStream) {
        var at = 0
            private set
        fun byte(v: Int) { out.write(v); at++; check(at > 0) { "the pack is over 2 GB" } }
        fun int(v: Int) { byte(v); byte(v ushr 8); byte(v ushr 16); byte(v ushr 24) }
        fun long(v: Long) { int(v.toInt()); int((v ushr 32).toInt()) }
        fun bytes(b: ByteArray) { out.write(b); at += b.size }
        fun align(to: Int) { while (at % to != 0) byte(0) }
        fun flush() = out.flush()
    }
}
