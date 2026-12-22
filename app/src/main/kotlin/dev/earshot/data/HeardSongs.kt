package dev.earshot.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import dev.earshot.engine.Fingerprint
import dev.earshot.engine.Fingerprinter
import dev.earshot.engine.Landmarks
import dev.earshot.engine.SongIndex
import dev.earshot.engine.Vetted
import java.io.File
import java.io.IOException
import java.util.BitSet

/**
 * Pieces of the songs this phone has come across, so that it can name them by itself the next time. It fills up by
 * listening: whatever had to be looked up online is remembered.
 */
class HeardSongs(context: Context) : SQLiteOpenHelper(context, "library.db", null, 2) {
    private val folder = File(context.filesDir, "library").apply { mkdirs() }
    private val file = File(folder, "heard.idx")
    @Volatile private var index: SongIndex? = null

    /** Learned since the last save: matched from memory, so learning a song never rewrites the file. */
    private val fresh = ArrayList<LongArray>()
    @Volatile private var freshIndex: SongIndex? = null

    override fun onCreate(db: SQLiteDatabase) = db.execSQL(
        """CREATE TABLE heard(n INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT NOT NULL UNIQUE, title TEXT NOT NULL, artist TEXT NOT NULL,
            album TEXT, year TEXT, genre TEXT, art TEXT, apple TEXT, preview TEXT, duration INTEGER,
            seen INTEGER NOT NULL, pieces INTEGER NOT NULL DEFAULT 1)"""
    )

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        // Up to version 1.3 there was a small library of chart hits. The song packs have taken its place.
        if (old < 2) db.execSQL("DROP TABLE IF EXISTS popular")
    }

    @Synchronized
    fun open() {
        if (index == null) index = SongIndex.open(file)
        for (old in listOf("popular.idx", "popular.idx.part")) File(folder, old).delete()
    }

    fun match(print: Fingerprint): Known? =
        listOfNotNull(index?.match(print), freshIndex?.match(print)).sortedByDescending { it.score }.firstNotNullOfOrNull { match ->
            song(match.song)?.let { Known(it, match.offsetSeconds) }
        }

    private fun song(number: Int): Song? = readableDatabase.rawQuery(
        "SELECT key, title, artist, album, year, genre, art, apple, preview, duration FROM heard WHERE n=?", arrayOf(number.toString()),
    ).use { c ->
        if (!c.moveToFirst()) return null
        fun text(i: Int) = if (c.isNull(i)) null else c.getString(i)
        Song(
            key = c.getString(0), title = c.getString(1), artist = c.getString(2), album = text(3), year = text(4), genre = text(5),
            artUrl = Vetted.cover(text(6)), appleId = Vetted.id(text(7)), previewUrl = Vetted.preview(text(8)), durationMs = if (c.isNull(9)) null else c.getLong(9),
        )
    }

    /** Remembers a piece of [song] that was heard [offsetSeconds] in. */
    @Synchronized
    fun learn(song: Song, print: Fingerprint, offsetSeconds: Double) {
        if (offsetSeconds < 0 || print.peakCount < 60) return
        val db = writableDatabase
        val known = db.rawQuery("SELECT n, pieces FROM heard WHERE key=?", arrayOf(song.key)).use { if (it.moveToFirst()) it.getInt(0) to it.getInt(1) else null }
        if (known != null && known.second >= MOST_PIECES) return
        val now = System.currentTimeMillis()
        val number = if (known == null) {
            db.insert("heard", null, ContentValues().apply {
                put("key", song.key); put("title", song.title); put("artist", song.artist)
                put("album", song.album); put("year", song.year); put("genre", song.genre); put("art", song.artUrl)
                put("apple", song.appleId); put("preview", song.previewUrl); put("duration", song.durationMs); put("seen", now)
            }).toInt()
        } else {
            db.execSQL("UPDATE heard SET pieces=pieces+1, seen=$now WHERE n=${known.first}")
            known.first
        }
        if (number !in 1 until Landmarks.MAX_SONGS) return
        fresh += Landmarks.forLibrary(print, number, (offsetSeconds * Fingerprinter.FRAMES_PER_SECOND).toInt())
        freshIndex = SongIndex.of(joined(fresh))
        if (fresh.size >= SAVE_EVERY) save()
    }

    /** Moves newly learned pieces into the file. */
    @Synchronized
    fun save() {
        if (fresh.isEmpty()) return
        try {
            SongIndex.merge(index, BitSet(), joined(fresh), file)
            index = SongIndex.open(file)
            fresh.clear()
            freshIndex = null
        } catch (e: IOException) {
            Log.w("SongGlow", "could not save learned songs", e)
        }
    }

    @Synchronized
    fun forget() {
        fresh.clear()
        freshIndex = null
        index = null
        file.delete()
        writableDatabase.delete("heard", null, null)
    }

    /** The keys of all songs in here. */
    fun keys(): List<String> = readableDatabase.rawQuery("SELECT key FROM heard", null).use { c -> List(c.count) { c.moveToNext(); c.getString(0) } }

    private fun joined(parts: List<LongArray>): LongArray {
        val all = LongArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) { p.copyInto(all, at); at += p.size }
        return all.apply { sort() }
    }

    private companion object {
        /** Enough pieces to cover a whole song. */
        const val MOST_PIECES = 24
        const val SAVE_EVERY = 16
    }
}
