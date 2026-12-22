package dev.earshot.packs

import dev.earshot.engine.PackWriter
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate

/** A song's fingerprint, thinned out for a pack. */
class Sound(val seconds: Int, val items: IntArray)

/** Shorter ones are ringtones, interludes and broken files. AcoustID has about eight values a second. */
private const val LEAST_VALUES = 8 * 40

fun readSounds(files: List<File>): Map<Int, Sound> {
    val sounds = HashMap<Int, Sound>()
    for (f in files) readPrints(f) { song, seconds, print -> if (print.size >= LEAST_VALUES) sounds[song] = Sound(seconds, PackWriter.thinned(print)) }
    return sounds
}

/**
 * Writes the packs and `index.json`, which says what there is.
 *
 * The world pack has the [world] songs that are known best across all countries. It comes with the app. The pack of a
 * country adds what else is played there, best known first, until both together have [each] songs. Where the charts do
 * not know that many, it goes on with what is known best everywhere.
 */
fun writePacks(songs: List<Wanted>, sounds: Map<Int, Sound>, world: Int, each: Int, folder: File, date: LocalDate = LocalDate.now()) {
    folder.mkdirs()
    val stamp = date.toString().replace("-", "")
    fun entry(s: Wanted) = sounds.getValue(s.id).let { PackWriter.Entry(s.title, s.artist, it.seconds.takeIf { n -> n > 0 }, it.items) }

    fun write(name: String, list: List<Wanted>): String {
        val file = File(folder, "$name-$stamp.pack")
        PackWriter.write(list.map(::entry), file)
        val sum = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        return """{"region":"$name","songs":${list.size},"file":"${file.name}","size":${file.length()},"sha256":"$sum"}"""
    }

    val known = songs.filter { it.id in sounds } // in order of how well they are known everywhere
    val everywhere = known.take(world)
    val inWorld = everywhere.mapTo(HashSet()) { it.id }
    println("${known.size} of ${songs.size} wanted songs have a sound. World: ${everywhere.size}")
    val lines = ArrayList<String>()
    lines += write("WORLD", everywhere)
    for (c in songs.flatMapTo(java.util.TreeSet()) { it.share.keys }) {
        val here = songs.filter { c in it.share }
        val local = here.filter { it.id in sounds && it.id !in inWorld }.sortedByDescending { it.share.getValue(c) }
        val more = (local + known.drop(world).filter { c !in it.share }).take((each - everywhere.size).coerceAtLeast(0))
        lines += write(c.uppercase(), more)
        // How much of what is played in the country are these songs?
        val all = here.sumOf { it.share.getValue(c).toDouble() }
        val mine = (everywhere + more).sumOf { (it.share[c] ?: 0f).toDouble() }
        println("%s: %6d songs with the world's, %6d of them from its own charts, %4.1f%% of what is played there".format(c, everywhere.size + more.size, (everywhere + more).count { c in it.share }, 100 * mine / all))
    }
    File(folder, "index.json").writeText("""{"version":${dev.earshot.engine.SongPack.VERSION},"date":"$date","packs":[""" + "\n" + lines.joinToString(",\n") + "\n]}\n")
}
