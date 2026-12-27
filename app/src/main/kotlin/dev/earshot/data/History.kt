package dev.earshot.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import dev.earshot.engine.Vetted
import dev.earshot.engine.looseKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Song(
    val id: Long = 0,
    /** Identifies the recording across sources. */
    val key: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val year: String? = null,
    val genre: String? = null,
    val label: String? = null,
    val artUrl: String? = null,
    val color: Int? = null,
    val appleId: String? = null,
    val previewUrl: String? = null,
    val shareUrl: String? = null,
    val durationMs: Long? = null,
    val favoriteAt: Long? = null,
) {
    val isFavorite: Boolean get() = favoriteAt != null

    /** This song, with whatever it lacks taken from [other]. */
    fun filledFrom(other: Song) = copy(
        album = album ?: other.album, year = year ?: other.year, genre = genre ?: other.genre, label = label ?: other.label,
        artUrl = artUrl ?: other.artUrl, color = color ?: other.color, appleId = appleId ?: other.appleId, previewUrl = previewUrl ?: other.previewUrl,
        shareUrl = shareUrl ?: other.shareUrl, durationMs = durationMs ?: other.durationMs,
    )
}

/** How a song got into the history. Stored by position, so only ever add to the end. */
enum class How { ON_DEVICE, CLOUD, SEARCH, THIS_PHONE, LATER }

data class Play(val id: Long, val at: Long, val how: How, val song: Song)

data class SongStats(val plays: Int, val firstAt: Long?, val artistPlays: Int, val artistSongs: Int)

/** A stretch of the day to filter the history by. */
enum class DayPart(val hours: IntRange) { MORNING(5..11), AFTERNOON(12..16), EVENING(17..21), NIGHT(22..28) }

data class HistoryFilter(val text: String = "", val from: Long? = null, val until: Long? = null, val part: DayPart? = null) {
    val isActive: Boolean get() = text.isNotBlank() || from != null || part != null
}

/** Songs and when they were heard. Kept on the phone only. */
class History(context: Context) : SQLiteOpenHelper(context, "history.db", null, 2) {
    private val ticks = MutableStateFlow(0)
    /** Ticks whenever anything stored here changes. */
    val changes: StateFlow<Int> = ticks.asStateFlow()

    init { setWriteAheadLoggingEnabled(true) }

    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE song(
                id INTEGER PRIMARY KEY, key TEXT NOT NULL UNIQUE, title TEXT NOT NULL, artist TEXT NOT NULL,
                album TEXT, year TEXT, genre TEXT, label TEXT, art TEXT, color INTEGER, apple TEXT,
                preview TEXT, share TEXT, duration INTEGER, favorite INTEGER, loose TEXT)"""
        )
        db.execSQL("CREATE INDEX song_loose ON song(loose)")
        db.execSQL(
            """CREATE TABLE play(
                id INTEGER PRIMARY KEY, song INTEGER NOT NULL REFERENCES song(id) ON DELETE CASCADE,
                at INTEGER NOT NULL, how INTEGER NOT NULL)"""
        )
        db.execSQL("CREATE INDEX play_at ON play(at)")
        db.execSQL("CREATE INDEX play_song ON play(song)")
        // Fingerprints heard while offline, waiting to be looked up.
        db.execSQL("CREATE TABLE waiting(id INTEGER PRIMARY KEY, at INTEGER NOT NULL, print BLOB NOT NULL)")
        db.execSQL(
            """CREATE TABLE usage(
                day INTEGER PRIMARY KEY, checks INTEGER NOT NULL DEFAULT 0, mic INTEGER NOT NULL DEFAULT 0,
                lookups INTEGER NOT NULL DEFAULT 0, songs INTEGER NOT NULL DEFAULT 0, local INTEGER NOT NULL DEFAULT 0)"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) {
            db.execSQL("ALTER TABLE song ADD COLUMN loose TEXT")
            db.rawQuery("SELECT id, title, artist FROM song", null).use { it.all { Triple(getLong(0), getString(1), getString(2)) } }.forEach { (id, title, artist) ->
                db.update("song", ContentValues().apply { put("loose", looseKey(title, artist)) }, "id=?", arrayOf(id.toString()))
            }
            db.execSQL("CREATE INDEX song_loose ON song(loose)")
        }
    }

    /**
     * Stores [song], or fills in whatever was missing from the copy already here. Returns the stored version.
     *
     * The library on the phone and the lookup service may spell the same recording differently. It keeps the name it came with first.
     */
    fun save(song: Song): Song {
        val db = writableDatabase
        val loose = looseKey(song.title, song.artist)
        if (songByKey(song.key) == null) one("SELECT $SONG FROM song s WHERE loose=? ORDER BY id LIMIT 1", loose)?.let { return save(it.filledFrom(song)) }
        val values = ContentValues().apply {
            put("key", song.key); put("title", song.title); put("artist", song.artist); put("loose", loose)
            song.album?.let { put("album", it) }; song.year?.let { put("year", it) }
            song.genre?.let { put("genre", it) }; song.label?.let { put("label", it) }
            song.artUrl?.let { put("art", it) }; song.color?.let { put("color", it) }
            song.appleId?.let { put("apple", it) }; song.previewUrl?.let { put("preview", it) }
            song.shareUrl?.let { put("share", it) }; song.durationMs?.let { put("duration", it) }
        }
        if (db.update("song", values, "key=?", arrayOf(song.key)) == 0) db.insertOrThrow("song", null, values)
        ticks.value++
        return songByKey(song.key)!!
    }

    fun songByKey(key: String): Song? = one("SELECT $SONG FROM song s WHERE key=?", key)
    fun song(id: Long): Song? = one("SELECT $SONG FROM song s WHERE id=?", id.toString())

    private fun one(sql: String, arg: String): Song? =
        readableDatabase.rawQuery(sql, arrayOf(arg)).use { if (it.moveToFirst()) it.song(0) else null }

    /**
     * Notes that [song] was heard at [at]. Hearing the same song again while it is still playing is one
     * listen, not two. Returns false in that case.
     */
    fun addPlay(song: Song, at: Long, how: How): Boolean {
        val db = writableDatabase
        val window = (song.durationMs ?: 0).coerceAtLeast(SAME_LISTEN)
        val repeat = db.rawQuery(
            "SELECT 1 FROM play WHERE song=? AND at BETWEEN ? AND ? LIMIT 1",
            arrayOf(song.id.toString(), (at - window).toString(), (at + window).toString()),
        ).use { it.moveToFirst() }
        if (repeat) return false
        db.insertOrThrow("play", null, ContentValues().apply { put("song", song.id); put("at", at); put("how", how.ordinal) })
        ticks.value++
        return true
    }

    fun plays(filter: HistoryFilter, limit: Int): List<Play> {
        val where = ArrayList<String>()
        val args = ArrayList<String>()
        for (word in filter.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            where += "(s.title LIKE ? ESCAPE '\\' OR s.artist LIKE ? ESCAPE '\\' OR s.album LIKE ? ESCAPE '\\')"
            val like = "%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            repeat(3) { args += like }
        }
        filter.from?.let { where += "p.at >= ?"; args += it.toString() }
        filter.until?.let { where += "p.at < ?"; args += it.toString() }
        filter.part?.let { part ->
            val hours = part.hours.map { it % 24 }.joinToString(",")
            where += "CAST(strftime('%H', p.at/1000, 'unixepoch', 'localtime') AS INTEGER) IN ($hours)"
        }
        val clause = if (where.isEmpty()) "" else "WHERE " + where.joinToString(" AND ")
        return readableDatabase.rawQuery(
            "SELECT p.id, p.at, p.how, $SONG FROM play p JOIN song s ON s.id=p.song $clause ORDER BY p.at DESC LIMIT $limit",
            args.toTypedArray(),
        ).use { it.all { plays() } }
    }

    fun latest(): Play? = plays(HistoryFilter(), 1).firstOrNull()

    /** When one song was heard, latest first. */
    fun playsOf(song: Long, limit: Int): List<Play> = readableDatabase.rawQuery(
        "SELECT p.id, p.at, p.how, $SONG FROM play p JOIN song s ON s.id=p.song WHERE s.id=? ORDER BY p.at DESC LIMIT $limit", arrayOf(song.toString()),
    ).use { it.all { plays() } }

    /** Other songs by [artist], most recently heard first. */
    fun songsBy(artist: String, except: Long): List<Song> = readableDatabase.rawQuery(
        "SELECT $SONG FROM song s LEFT JOIN play p ON p.song=s.id WHERE s.artist=? AND s.id<>? GROUP BY s.id ORDER BY MAX(p.at) DESC LIMIT 20",
        arrayOf(artist, except.toString()),
    ).use { it.all { song(0) } }

    /** Favourites, newest first, each with the last time it was heard. */
    fun favorites(): List<Play> = readableDatabase.rawQuery(
        "SELECT 0, COALESCE((SELECT MAX(at) FROM play WHERE song=s.id), s.favorite), 0, $SONG FROM song s " +
            "WHERE s.favorite IS NOT NULL ORDER BY s.favorite DESC", null,
    ).use { it.all { plays() } }

    fun setFavorite(song: Long, on: Boolean) {
        writableDatabase.update(
            "song", ContentValues().apply { if (on) put("favorite", System.currentTimeMillis()) else putNull("favorite") },
            "id=?", arrayOf(song.toString()),
        )
        ticks.value++
    }

    fun removePlay(id: Long) {
        writableDatabase.delete("play", "id=?", arrayOf(id.toString()))
        tidy()
        ticks.value++
    }

    /** Forgets a song altogether. Returns the listens that went with it, for [restore]. */
    fun removeSong(id: Long): List<Play> {
        val plays = playsOf(id, 10_000)
        writableDatabase.delete("song", "id=?", arrayOf(id.toString()))
        ticks.value++
        return plays
    }

    /** Puts back what [removePlay] or [removeSong] took out. */
    fun restore(song: Song, plays: List<Play>) {
        val id = save(song).id
        writableDatabase.transaction {
            for (p in plays) insert("play", null, ContentValues().apply { put("song", id); put("at", p.at); put("how", p.how.ordinal) })
            song.favoriteAt?.let { update("song", ContentValues().apply { put("favorite", it) }, "id=?", arrayOf(id.toString())) }
        }
        ticks.value++
    }

    /** Forgets every listen. Favourites stay. */
    fun clear() {
        val db = writableDatabase
        db.transaction { delete("play", null, null); delete("waiting", null, null) }
        tidy()
        // Until this, the database's log on the phone still holds what was deleted.
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        ticks.value++
    }

    /** Drops the details of songs that are neither in the history nor a favourite. A song that lost its heart keeps them until the next start. */
    fun tidy() {
        writableDatabase.execSQL("DELETE FROM song WHERE favorite IS NULL AND id NOT IN (SELECT song FROM play)")
    }

    fun countSince(at: Long): Int = number("SELECT COUNT(*) FROM play WHERE at > $at")

    fun stats(song: Song): SongStats {
        val artist = arrayOf(song.artist)
        return SongStats(
            plays = number("SELECT COUNT(*) FROM play WHERE song=${song.id}"),
            firstAt = readableDatabase.rawQuery("SELECT MIN(at) FROM play WHERE song=${song.id}", null)
                .use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null },
            artistPlays = number("SELECT COUNT(*) FROM play p JOIN song s ON s.id=p.song WHERE s.artist=?", artist),
            artistSongs = number("SELECT COUNT(DISTINCT s.id) FROM play p JOIN song s ON s.id=p.song WHERE s.artist=?", artist),
        )
    }

    fun wait(at: Long, print: ByteArray) {
        val db = writableDatabase
        db.insert("waiting", null, ContentValues().apply { put("at", at); put("print", print) })
        db.execSQL("DELETE FROM waiting WHERE id NOT IN (SELECT id FROM waiting ORDER BY at DESC LIMIT $MOST_WAITING)")
    }

    /** Songs that were named without a connection and still have no cover. */
    fun songsWithoutCover(limit: Int): List<Song> = readableDatabase.rawQuery(
        "SELECT $SONG FROM song s LEFT JOIN play p ON p.song=s.id WHERE s.art IS NULL GROUP BY s.id ORDER BY MAX(p.at) DESC LIMIT $limit", null,
    ).use { it.all { song(0) } }

    /** There is no cover to be found for this song, so it is not looked for again. */
    fun hasNoCover(song: Long) { writableDatabase.update("song", ContentValues().apply { put("art", "") }, "id=? AND art IS NULL", arrayOf(song.toString())) }

    fun nextWaiting(): Triple<Long, Long, ByteArray>? =
        readableDatabase.rawQuery("SELECT id, at, print FROM waiting ORDER BY at DESC LIMIT 1", null)
            .use { if (it.moveToFirst()) Triple(it.getLong(0), it.getLong(1), it.getBlob(2)) else null }

    fun doneWaiting(id: Long) { writableDatabase.delete("waiting", "id=?", arrayOf(id.toString())) }

    data class Usage(val day: Long, val checks: Int, val micMs: Long, val lookups: Int, val songs: Int, val local: Int)

    fun addUsage(day: Long, micMs: Long, lookups: Int, song: Boolean, local: Boolean) {
        writableDatabase.execSQL(
            """INSERT INTO usage(day, checks, mic, lookups, songs, local) VALUES(?,1,?,?,?,?)
               ON CONFLICT(day) DO UPDATE SET checks=checks+1, mic=mic+excluded.mic, lookups=lookups+excluded.lookups,
               songs=songs+excluded.songs, local=local+excluded.local""",
            arrayOf<Any>(day, micMs, lookups, if (song) 1 else 0, if (local) 1 else 0),
        )
    }

    fun usage(days: Int): List<Usage> =
        readableDatabase.rawQuery("SELECT day, checks, mic, lookups, songs, local FROM usage ORDER BY day DESC LIMIT $days", null).use { c ->
            c.all { Usage(getLong(0), getInt(1), getLong(2), getInt(3), getInt(4), getInt(5)) }
        }

    private fun number(sql: String, args: Array<String>? = null): Int =
        readableDatabase.rawQuery(sql, args).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun <T> Cursor.all(read: Cursor.() -> T): List<T> = ArrayList<T>(count).also { while (moveToNext()) it += read() }

    private fun Cursor.plays() = Play(getLong(0), getLong(1), How.entries.getOrElse(getInt(2)) { How.CLOUD }, song(3))

    private fun Cursor.song(at: Int): Song {
        fun text(i: Int) = if (isNull(at + i)) null else getString(at + i)
        fun long(i: Int) = if (isNull(at + i)) null else getLong(at + i)
        return Song(
            id = getLong(at), key = getString(at + 1), title = getString(at + 2), artist = getString(at + 3),
            album = text(4), year = text(5), genre = text(6), label = text(7), artUrl = Vetted.cover(text(8)),
            color = long(9)?.toInt(), appleId = Vetted.id(text(10)), previewUrl = Vetted.preview(text(11)), shareUrl = Vetted.page(text(12)),
            durationMs = long(13), favoriteAt = long(14),
        )
    }

    private companion object {
        const val SONG = "s.id, s.key, s.title, s.artist, s.album, s.year, s.genre, s.label, s.art, s.color, s.apple, s.preview, s.share, s.duration, s.favorite"
        const val SAME_LISTEN = 8 * 60_000L
        const val MOST_WAITING = 40
    }
}
