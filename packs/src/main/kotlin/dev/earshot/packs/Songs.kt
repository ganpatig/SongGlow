package dev.earshot.packs

import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.sqrt

/** A song that people listen to, and how much in which country. */
class Wanted(
    /** Its place among all songs, best known first. */
    val id: Int,
    val title: String,
    val artist: String,
    /** Everyone who may be credited, in any script. */
    val names: List<String>,
    /** Their ids at MusicBrainz. */
    val artistIds: List<String>,
    /** Its share of all listening in a country, in millionths. */
    val share: Map<String, Float>,
)

private fun list(s: String?) = if (s.isNullOrEmpty()) emptyList() else s.split(';')
private fun shares(s: String?) = if (s.isNullOrEmpty()) emptyMap() else s.split(' ').associate { it.substringBefore(':') to it.substringAfter(':').toFloat() }

private fun <T> readLines(file: File, each: (List<String>) -> T): List<T> =
    GZIPInputStream(file.inputStream(), 1 shl 16).bufferedReader().useLines { l -> l.map { each(it.split('\t')) }.toList() }

/** Who may be credited for a song. */
private class Artist(val name: String, val others: List<String>, val ids: List<String>)

/** `artists.tsv.gz`: id, name, other names in any script, MusicBrainz ids. */
private fun readArtists(file: File) = readLines(file) { p -> p[0] to Artist(p[1], list(p[2]), list(p[3])) }.toMap()

/** `wanted.tsv.gz`: number, title, artist, artist ids, `us:123.4 gb:5.6`. */
fun readWanted(file: File, artists: File): List<Wanted> {
    val who = readArtists(artists)
    return readLines(file) { p ->
        val a = list(p[3]).map(who::getValue)
        Wanted(p[0].toInt(), p[1], p[2], a.flatMap { listOf(it.name) + it.others }.distinct(), a.flatMap { it.ids }.distinct(), shares(p[4]))
    }.also { all -> all.forEachIndexed { i, s -> check(s.id == i) { "line $i has number ${s.id}" } } }
}

/**
 * Merges what the charts list several times, such as a single and its album version.
 * [charts]: title, artist ids with the main one first, and the listening per country, which can be an estimate.
 */
fun merge(charts: File, artists: File, most: Int, target: File) {
    class Song(var title: String, var shown: List<String>, val artists: LinkedHashSet<String>, val streams: HashMap<String, Float>, var top: Float)
    val who = readArtists(artists)
    val songs = LinkedHashMap<String, Song>()
    var rows = 0
    readLines(charts) { p ->
        rows++
        val ids = list(p[1]).filter { it in who }
        val key = Names.key(p[0])
        if (ids.isNotEmpty() && key != null && !Names.isNoSong(p[0]) && !Names.isNoSong(who.getValue(ids[0]).name)) {
            val streams = shares(p[2])
            val top = streams.values.maxOrNull() ?: 0f
            val s = songs.getOrPut(key + "|" + ids[0]) { Song(p[0], ids, LinkedHashSet(), HashMap(), top) }
            // The best known of them gives the name.
            if (top > s.top) { s.title = p[0]; s.shown = ids; s.top = top }
            s.artists += ids
            for ((c, n) in streams) s.streams.merge(c, n, ::maxOf)
        }
    }
    val all = HashMap<String, Double>()
    for (s in songs.values) for ((c, n) in s.streams) all.merge(c, n.toDouble(), Double::plus)
    // Known everywhere beats known very well in one place: the root keeps a single country from deciding alone.
    class Ranked(val song: Song, val share: Map<String, Float>) { val world = share.values.sumOf { sqrt(it.toDouble()) } }
    val ranked = songs.values.map { s -> Ranked(s, s.streams.mapValues { (c, n) -> (n / all.getValue(c) * 1e6).toFloat() }) }
    val keep = HashSet<Ranked>()
    for (c in all.keys) keep += ranked.filter { c in it.share }.sortedByDescending { it.share.getValue(c) }.take(most)
    val out = keep.sortedByDescending { it.world }
    fun number(v: Float) = if (v >= 100) Math.round(v).toString() else "%.${if (v >= 10) 1 else if (v >= 1) 2 else 3}f".format(java.util.Locale.ROOT, v)
    GZIPOutputStream(target.outputStream()).bufferedWriter().use { w ->
        out.forEachIndexed { i, r ->
            fun clean(s: String) = s.replace('\t', ' ').trim()
            w.append("$i\t${clean(Names.display(r.song.title))}\t${r.song.shown.take(3).joinToString(", ") { clean(who.getValue(it).name) }}\t")
            w.append((r.song.shown + r.song.artists).distinct().joinToString(";")).append('\t')
            w.append(r.share.entries.filter { it.value >= 0.002f }.sortedByDescending { it.value }.joinToString(" ") { "${it.key}:${number(it.value)}" }).append('\n')
        }
    }
    println("$rows entries, ${songs.size} songs, ${out.size} of them wanted")
}

/** Finds the wanted song that a title and an artist credit stand for. The best known one wins if two share both. */
class ByName(songs: List<Wanted>) {
    private val titles = HashSet<String>()
    private val found = HashMap<String, Int>()
    private val ids = HashMap<String, Int>()

    init {
        for (s in songs) {
            val t = Names.key(s.title) ?: continue
            titles += t
            for (n in s.names) for (a in Names.spellings(n)) found.putIfAbsent("$t|$a", s.id)
            for (a in s.artistIds) ids.putIfAbsent("$t|$a", s.id)
        }
    }

    fun find(title: String, credit: String, artistIds: List<String> = emptyList()): Int? {
        val t = Names.key(title) ?: return null
        if (t !in titles) return null
        for (a in artistIds) ids["$t|$a"]?.let { return it }
        for (a in Names.artists(credit)) found["$t|$a"]?.let { return it }
        return null
    }
}
