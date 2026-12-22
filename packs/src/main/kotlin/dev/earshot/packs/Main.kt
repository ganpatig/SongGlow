package dev.earshot.packs

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Makes the song packs from open data. Every step reads and writes files, so they can run on different machines:
 *
 *  0. `merge <charts> <artists> <most per country> <wanted>`  one entry per song
 *  1. `ids <wanted> <artists> <ids.tsv>`  MusicBrainz' list of songs on standard input: which recording ids does each song have?
 *  2. `votes <wanted> <artists> <ids.tsv> <part> <parts> <votes.tsv>`  AcoustID: which cluster of fingerprints is it?
 *  3. `choose <wanted> <artists> <gigabytes> <plan.tsv.gz> <votes.tsv>...`  which fingerprint, from as few files as possible?
 *     Files called `plan-…` among the votes are plans carried out before. Their songs are there already
 *  4. `fetch <plan.tsv.gz> <part> <parts> <prints.bin>`  gets them
 *  5. `pack <wanted> <artists> <songs for all> <songs per country> <folder> <prints.bin>...`  writes the packs
 */
fun main(args: Array<String>) {
    val a = args.drop(1)
    when (args.firstOrNull()) {
        "merge" -> merge(File(a[0]), File(a[1]), a[2].toInt(), File(a[3]))
        "ids" -> ids(ByName(readWanted(File(a[0]), File(a[1]))), System.`in`, File(a[2]))
        "votes" -> votes(ByName(readWanted(File(a[0]), File(a[1]))), File(a[2]), a[3].toInt(), a[4].toInt(), File(a[5]))
        "choose" -> choose(readWanted(File(a[0]), File(a[1])), a[2].toDouble(), File(a[3]), a.drop(4).map(::File))
        "fetch" -> fetch(File(a[0]), a[1].toInt(), a[2].toInt(), File(a[3]))
        "pack" -> writePacks(readWanted(File(a[0]), File(a[1])), readSounds(a.drop(5).map(::File)), a[2].toInt(), a[3].toInt(), File(a[4]))
        else -> error("Unknown step ${args.firstOrNull()}")
    }
}

/** Files read at a time. AcoustID is a small project, so this stays low. */
private const val THREADS = 2

/** Songs by MusicBrainz id. The ids of different recordings of one song all count, since AcoustID keeps them apart by sound. */
private fun ids(names: ByName, dump: InputStream, out: File) {
    var rows = 0L
    var found = 0
    out.bufferedWriter().use { w ->
        var column = emptyMap<String, Int>()
        dump.bufferedReader(Charsets.UTF_8).forEachLine { l ->
            val p = csv(l)
            if (column.isEmpty()) { column = p.withIndex().associate { it.value to it.index }; return@forEachLine }
            rows++
            val title = p.getOrNull(column.getValue("recording_name")) ?: return@forEachLine
            val song = names.find(title, p[column.getValue("artist_credit_name")], p[column.getValue("artist_mbids")].trim('{', '}').split(',')) ?: return@forEachLine
            w.append(p[column.getValue("recording_mbid")]).append('\t').append(song.toString()).append('\n')
            found++
        }
    }
    println("$rows recordings at MusicBrainz, $found of them wanted")
}

private fun csv(line: String): List<String> {
    if ('"' !in line) return line.split(',')
    val out = ArrayList<String>(12)
    val b = StringBuilder()
    var quoted = false
    var i = 0
    while (i < line.length) {
        val c = line[i++]
        when {
            c == '"' && quoted && i < line.length && line[i] == '"' -> { b.append('"'); i++ }
            c == '"' -> quoted = !quoted
            c == ',' && !quoted -> { out += b.toString(); b.setLength(0) }
            else -> b.append(c)
        }
    }
    out += b.toString()
    return out
}

/** Days split into [parts] stretches of about the same size. */
private fun stretch(days: List<Tables.Day>, tables: List<String>, part: Int, parts: Int): List<Tables.Day> {
    val size = days.map { d -> tables.sumOf { d.sizes[it] ?: 0 } }
    val all = size.sum()
    var sum = 0L
    return days.filterIndexed { i, _ -> val at = sum; sum += size[i]; (at * parts / all).toInt() == part }
}

private val YEARS = 2011..java.time.LocalDate.now().year

private fun votes(names: ByName, ids: File, part: Int, parts: Int, out: File) {
    val byId = HashMap<java.util.UUID, Int>().apply { ids.forEachLine { l -> put(java.util.UUID.fromString(l.substringBefore('\t')), l.substringAfter('\t').toInt()) } }
    val days = stretch(Tables.days(YEARS), listOf("meta", "track_meta", "track_mbid"), part, parts)
    println("days ${days.first()} to ${days.last()}")

    // The names that people's music files carried: which entries mean one of our songs?
    val meta = LongMap(1 shl 22)
    Tables.read(days, "meta", THREADS, { ArrayList<LongArray>() }, { l, into ->
        val song = l.text("track")?.let { t -> l.text("artist")?.let { names.find(t, it) } }
        if (song != null) into += longArrayOf(l.number("id")!!, song.toLong())
    }) { for ((id, song) in it) meta[id] = song.toInt() }
    println("${meta.size} names of wanted songs")

    val votes = HashMap<Long, IntArray>()
    fun vote(song: Int, track: Long, n: Int) { votes.getOrPut((song.toLong() shl 40) or track) { IntArray(1) }[0] += n }
    // The same pair comes again whenever its count has grown, so the last one stands for all.
    Tables.read(days, "track_meta", THREADS, { ArrayList<LongArray>() }, { l, into ->
        val song = meta[l.number("meta_id") ?: -1]
        if (song >= 0) into += longArrayOf(song.toLong(), l.number("track_id")!!, l.number("submission_count") ?: 1)
    }) { for ((song, track, n) in it) vote(song.toInt(), track, n.coerceIn(1, 50).toInt()) }
    Tables.read(days, "track_mbid", THREADS, { ArrayList<LongArray>() }, { l, into ->
        val song = l.text("mbid")?.let { runCatching { byId[java.util.UUID.fromString(it)] }.getOrNull() }
        if (song != null) into += longArrayOf(song.toLong(), l.number("track_id")!!, l.number("submission_count") ?: 1)
    }) { for ((song, track, n) in it) vote(song.toInt(), track, 2 * n.coerceIn(1, 50).toInt()) }
    out.bufferedWriter().use { w -> for ((k, n) in votes) w.append("${k ushr 40}\t${k and 0xffffffffffL}\t${n[0]}\n") }
    println("${votes.size} votes for ${votes.keys.mapTo(HashSet()) { it ushr 40 }.size} songs")
}

private fun choose(songs: List<Wanted>, gigabytes: Double, plan: File, files: List<File>) {
    val (earlier, counted) = files.partition { it.name.startsWith("plan-") }
    val votes = HashMap<Long, Int>()
    for (f in counted) f.forEachLine { l -> val (s, t, n) = l.split('\t'); votes.merge((s.toLong() shl 40) or t.toLong(), n.toInt(), Int::plus) }
    // The cluster that most people's files agree on.
    val best = HashMap<Int, Pair<Long, Int>>()
    val total = HashMap<Int, Int>()
    for ((k, n) in votes) {
        val song = (k ushr 40).toInt()
        total.merge(song, n, Int::plus)
        val b = best[song]
        val track = k and 0xffffffffffL
        if (b == null || n > b.second || (n == b.second && track < b.first)) best[song] = track to n
    }
    // One cluster can only be one song: the best known of those that claim it, unless another has far more votes.
    val songOf = HashMap<Long, Int>()
    for ((song, b) in best.entries.sortedBy { it.key }) {
        val other = songOf[b.first]
        if (other == null || b.second > 3 * best.getValue(other).second) songOf[b.first] = song
    }
    println("${best.size} songs are at AcoustID, ${songOf.size} of them have a cluster of their own; one vote only: ${best.values.count { it.second <= 1 }}")
    val there = HashSet<Int>()
    for (f in earlier) lines(f) { there += it.split('\t')[2].toInt() }

    val days = Tables.days(YEARS)
    val prints = HashMap<String, ArrayList<Print>>()
    val seen = HashSet<Long>()
    // Thousands of small files: most of the time goes into waiting for the next.
    Tables.read(days, "track_fingerprint", 3 * THREADS, { ArrayList<Pair<String, Print>>() }, { l, into ->
        val song = songOf[l.number("track_id") ?: -1]
        if (song != null) into += (l.text("created") ?: "").take(10) to Print(song, l.number("fingerprint_id")!!, (l.number("submission_count") ?: 1).toInt())
    }) { for ((day, p) in it) if (seen.add(p.id)) prints.getOrPut(day) { ArrayList() } += p }
    println("${seen.size} fingerprints to choose from, on ${prints.size} days")

    // Fingerprints made before the first file are in one of the first files. Their numbers tell in which.
    val dated = days.associateBy { it.date }
    val early = prints.filterKeys { it !in dated }
    if (early.isNotEmpty()) {
        val first = days.filter { (it.sizes["fingerprint"] ?: 0) > 0 }.take(40)
        val starts = first.map { d -> d to Tables.patiently("$d") { var id = 0L; GZIPInputStream(Tables.open(d.url("fingerprint"))).use { s -> val b = ByteArray(200); var n = 0; while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }; id = Regex(""""id": ?(\d+)""").find(b.decodeToString())!!.groupValues[1].toLong() }; id } }
        for ((day, list) in early) { prints.remove(day); for (p in list) { val d = starts.lastOrNull { it.second <= p.id }?.first ?: continue; prints.getOrPut(d.date) { ArrayList() } += p } }
        println("${early.values.sumOf { it.size }} older ones are in the first files: " + starts.take(16).joinToString { "${it.first} from ${it.second}" })
    }

    val worth = worth(songs)
    // An entry whose sound belongs to another one is known by that name.
    val owned = HashMap<Int, ArrayList<Int>>()
    for ((song, b) in best) owned.getOrPut(songOf.getValue(b.first)) { ArrayList() } += song
    fun known(song: Int) = owned.getValue(song).sumOf { worth[it] }
    var heard = there.sumOf(::known)
    println("to begin with: ${there.size} songs, %.2f%% of all listening. With every song at AcoustID it would be %.2f%%".format(100 * heard, 100 * songOf.values.sumOf(::known)))
    val missing = songOf.values.filterTo(HashSet()) { it !in there }
    val out = StringBuilder()
    var n = 0
    var bytes = 0L
    pickDays(prints, dated.filterValues { (it.sizes["fingerprint"] ?: 0) > 0 }.mapValues { it.value.sizes.getValue("fingerprint") }, ::known, missing, (gigabytes * 1e9).toLong()) { day, list ->
        for (p in list) { out.append("$day\t${p.id}\t${p.song}\t${best.getValue(p.song).second}\t${total.getValue(p.song)}\n"); there += p.song; heard += known(p.song) }
        bytes += dated.getValue(day).sizes.getValue("fingerprint")
        if (++n % 50 == 0 || n in listOf(1, 3, 10, 25)) println("$n files, %.1f GB: ${there.size} songs, %.2f%% of all listening".format(bytes / 1e9, 100 * heard))
    }
    println("$n files, %.1f GB: ${there.size} songs, %.2f%% of all listening, ${missing.size} left out".format(bytes / 1e9, 100 * heard))
    GZIPOutputStream(plan.outputStream()).bufferedWriter().use { it.append(out) }
}

/** A fingerprint of a song, and how many people sent it in. */
class Print(val song: Int, val id: Long, val count: Int)

/** What each song is worth: its part of all listening in a country, on average over the countries. */
fun worth(songs: List<Wanted>): DoubleArray {
    val all = HashMap<String, Double>()
    for (s in songs) for ((c, n) in s.share) all.merge(c, n.toDouble(), Double::plus)
    return DoubleArray(songs.size) { i -> songs[i].share.entries.sumOf { (c, n) -> n / all.getValue(c) } / all.size }
}

/**
 * Chooses the days whose files are read, of [most] bytes together at most: the one that adds most for its size, again and
 * again. Takes the songs it gets out of [missing], and gives [each] day with the fingerprint that most people sent in.
 */
fun pickDays(prints: Map<String, List<Print>>, sizes: Map<String, Long>, worth: (Int) -> Double, missing: MutableSet<Int>, most: Long, each: (String, List<Print>) -> Unit) {
    // Every file costs a little, however small it is.
    fun gain(day: String, songs: Set<Int>) = songs.sumOf(worth) / (sizes.getValue(day) + 2_000_000.0)
    fun left(day: String) = prints.getValue(day).filter { it.song in missing }.groupBy { it.song }
    // Gains only ever shrink, so a day is only counted again when it could be next.
    val queue = java.util.PriorityQueue<Pair<String, Double>>(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
    for (d in prints.keys) if (d in sizes) queue += d to gain(d, left(d).keys)
    var bytes = 0L
    while (queue.isNotEmpty() && missing.isNotEmpty()) {
        val (day, before) = queue.poll()
        val here = left(day)
        if (here.isEmpty()) continue
        val now = gain(day, here.keys)
        if (now < before * 0.999) { queue += day to now; continue }
        bytes += sizes.getValue(day)
        if (bytes > most) return
        missing -= here.keys
        each(day, here.values.map { list -> list.maxWith(compareBy<Print> { it.count }.thenByDescending { it.id }) })
    }
}

private fun lines(file: File, each: (String) -> Unit) = GZIPInputStream(file.inputStream()).bufferedReader().forEachLine(action = each)

private fun fetch(plan: File, part: Int, parts: Int, out: File) {
    val wanted = HashSet<String>()
    val songOf = LongMap(1 shl 19)
    lines(plan) { l -> val p = l.split('\t'); wanted += p[0]; songOf[p[1].toLong()] = p[2].toInt() }
    // The largest files first, each to the part with the least to do.
    val days = Tables.days(wanted.mapTo(java.util.TreeSet()) { it.take(4).toInt() }).filter { it.date in wanted }
    val load = LongArray(parts)
    val mine = days.sortedByDescending { it.sizes.getValue("fingerprint") }.filter { d -> val p = load.indices.minBy { load[it] }; load[p] += d.sizes.getValue("fingerprint"); p == part }
    println("${mine.size} files, ${load[part] / 1_000_000} MB")
    var n = 0
    DataOutputStream(BufferedOutputStream(GZIPOutputStream(out.outputStream()), 1 shl 18)).use { w ->
        Tables.read(mine, "fingerprint", THREADS, { ArrayList<Triple<Int, Int, IntArray>>() }, { l, into ->
            val song = songOf[l.number("id") ?: -1]
            if (song >= 0) into += Triple(song, (l.number("length") ?: 0).toInt(), l.numbers("fingerprint")!!)
        }) { for ((song, seconds, print) in it) { w.writeInt(song); w.writeInt(seconds); w.writeInt(print.size); for (v in print) w.writeInt(v); n++ } }
    }
    println("$n fingerprints")
}

fun readPrints(file: File, each: (song: Int, seconds: Int, print: IntArray) -> Unit) {
    DataInputStream(BufferedInputStream(GZIPInputStream(file.inputStream()), 1 shl 18)).use { r ->
        while (true) {
            val song = try { r.readInt() } catch (_: java.io.EOFException) { return }
            val seconds = r.readInt()
            each(song, seconds, IntArray(r.readInt()) { r.readInt() })
        }
    }
}

/** A plain map from long to int, because there are millions of entries. Gives -1 for what it does not know. */
private class LongMap(capacity: Int) {
    private var keys = LongArray(Integer.highestOneBit(capacity) * 2)
    private var values = IntArray(keys.size)
    var size = 0
        private set

    private fun slot(k: Long, of: LongArray): Int {
        var i = ((k * -0x61c8864680b583ebL) ushr 32).toInt() and (of.size - 1)
        while (of[i] != 0L && of[i] != k) i = (i + 1) and (of.size - 1)
        return i
    }

    operator fun get(k: Long): Int { val i = slot(k, keys); return if (keys[i] == k) values[i] else -1 }

    operator fun set(k: Long, v: Int) {
        if (size * 5L > keys.size * 3L) {
            val old = keys; val was = values
            keys = LongArray(old.size * 2); values = IntArray(keys.size)
            for (i in old.indices) if (old[i] != 0L) { val j = slot(old[i], keys); keys[j] = old[i]; values[j] = was[i] }
        }
        val i = slot(k, keys)
        if (keys[i] == 0L) { keys[i] = k; size++ }
        values[i] = v
    }
}
