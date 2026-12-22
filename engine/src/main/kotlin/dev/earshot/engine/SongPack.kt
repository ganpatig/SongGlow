package dev.earshot.engine

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** What a pack knows about a song, apart from its sound. */
data class PackSong(val title: String, val artist: String, val durationMs: Long?)

/**
 * Tens of thousands of songs in one read-only file. It is mapped into memory, so it takes no heap, and the system can
 * drop its pages whenever memory is short.
 *
 * The sound of a song is kept the way AcoustID describes it: as items of 16 numbers from 0 to 3, each saying how the
 * notes change in a certain way around that moment. AcoustID has one every eighth of a second and covers the first two
 * minutes. Every fourth of them is enough here, which makes about 1 KB per song.
 *
 * All numbers are little-endian. The file is made of:
 *
 *  1. sixteen integers: magic, version, songs, items, then the byte offset of each part and the total size
 *  2. *starts*: the item each song begins with, and one more for the end of the last song
 *  3. *codes*: for every song the first byte of all its items, then the second, the third and the fourth. A byte holds
 *     four of the numbers. Laid out like this, many places can be compared at once
 *  4. *names*: where each song's text starts, then the texts: title, artist and seconds, separated by tabs
 *  5. *keys*: a hash of each song's [songKey]
 */
class SongPack private constructor(val data: ByteBuffer, private val file: File?) {
    val songs: Int = data.getInt(8)
    val items: Int = data.getInt(12)
    val starts: Int = data.getInt(16)
    val codes: Int = data.getInt(20)
    private val names = data.getInt(24)
    private val keys = data.getInt(28)
    private val texts = names + (songs + 1) * 4

    fun start(song: Int): Int = data.getInt(starts + song * 4)

    /** The 16 numbers of item [at] of a song, two bits each. The song begins with item [start] of the pack and has [length] of them. */
    internal fun item(start: Int, length: Int, at: Int): Int {
        var all = 0
        for (row in 0 until 4) all = all or (data.get(codes + start * 4 + row * length + at).toInt() and 255 shl (8 * row))
        return all
    }

    fun song(number: Int): PackSong? {
        if (number !in 0 until songs) return null
        val from = data.getInt(names + number * 4)
        val until = data.getInt(names + number * 4 + 4)
        if (from < 0 || until < from || until - from > LONGEST_TEXT || until > keys - texts) return null
        val bytes = ByteArray(until - from)
        for (i in bytes.indices) bytes[i] = data.get(texts + from + i)
        val parts = String(bytes, Charsets.UTF_8).split('\t')
        if (parts.size < 2) return null
        return PackSong(parts[0], parts[1], parts.getOrNull(2)?.toLongOrNull()?.takeIf { it in 1..36_000 }?.times(1000))
    }

    fun key(number: Int): Long = data.getLong(keys + number * 8)

    override fun toString() = "SongPack(${file?.name}, $songs songs)"

    companion object {
        const val MAGIC = 0x4b504753 // "SGPK"
        const val VERSION = 2
        const val MOST_SONGS = 1 shl 20
        internal const val HEAD = 64
        internal const val LONGEST_TEXT = 1000

        /** AcoustID has one item every 1365 samples at 11,025 Hz. Only every fourth is stored. */
        const val EVERY = 4
        const val ITEM_SECONDS = EVERY * 1365.0 / 11025

        /** AcoustID's 16 values in the order and code they are stored in: value n is a plain number in the bits 2n and 2n + 1. */
        fun plain(raw: Int): Int {
            var out = 0
            for (n in 0 until 16) {
                val g = (raw ushr (30 - 2 * n)) and 3
                out = out or ((g xor (g ushr 1)) shl (2 * n)) // they come in Gray code
            }
            return out
        }

        /** A steady 64-bit hash of a [songKey], the same on the phone and where packs are made. */
        fun keyOf(key: String): Long {
            var h = -0x340d631b7bdddcdbL // FNV-1a
            for (b in key.toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
            return h
        }

        /** Null when there is no such file, or it is not a pack this version can read. */
        fun open(file: File): SongPack? = try {
            FileInputStream(file).use { open(it.channel, 0, file.length(), file) }
        } catch (_: IOException) { null }

        /** Opens a pack that lies uncompressed inside another file, such as the installed app. */
        fun open(channel: FileChannel, offset: Long, length: Long, file: File? = null): SongPack? {
            if (length < HEAD || length > Int.MAX_VALUE) return null
            return of(channel.map(FileChannel.MapMode.READ_ONLY, offset, length), file)
        }

        internal fun of(bytes: ByteBuffer, file: File? = null): SongPack? {
            val data = bytes.order(ByteOrder.LITTLE_ENDIAN)
            val size = data.capacity().toLong()
            if (size < HEAD || data.getInt(0) != MAGIC || data.getInt(4) != VERSION || data.getInt(32).toLong() != size) return null
            val songs = data.getInt(8)
            val items = data.getInt(12)
            if (songs !in 0..MOST_SONGS || items < 0) return null
            // The parts must follow one another inside the file, and so must the songs.
            val starts = data.getInt(16); val codes = data.getInt(20); val names = data.getInt(24); val keys = data.getInt(28)
            if (starts < HEAD || codes < starts + (songs + 1L) * 4 || names < codes + items * 4L || keys < names + (songs + 1L) * 4 || keys + songs * 8L > size) return null
            var last = 0
            for (i in 0..songs) data.getInt(starts + i * 4).let { if (it < last || it > items) return null; last = it }
            return SongPack(data, file)
        }
    }
}
