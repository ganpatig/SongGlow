package dev.earshot.data

import android.content.Context
import android.net.Network
import android.util.Log
import dev.earshot.engine.Download
import dev.earshot.engine.PackIndex
import dev.earshot.engine.PackOffer
import dev.earshot.engine.PackSong
import dev.earshot.engine.SongPack
import dev.earshot.engine.SongSearch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.URL

/** How the download of a region's songs is going. */
sealed interface Getting {
    data object Waiting : Getting
    data class Loading(val bytes: Long, val of: Long) : Getting
    /** It broke off, and is tried again later. */
    data object Interrupted : Getting
    data object NoSpace : Getting
}

/**
 * The song packs on this phone: the songs known all over the world, which come with the app, and those of the regions
 * someone chose. They are files that are never changed, only replaced, and nothing in them runs.
 */
class Packs(private val context: Context) {
    class Here(val region: String, val file: File, val pack: SongPack)

    private val folder = File(context.filesDir, "packs").apply { mkdirs() }
    private val index = File(folder, "index.json")
    private val download = Download()
    private var world: SongPack? = null
    private var opened = false

    /** What to search, in this order. It is swapped as a whole, so a search keeps what it began with. */
    @Volatile var shelves: List<SongSearch.Shelf> = emptyList()
        private set
    private var keys = LongArray(0)

    private val regions = MutableStateFlow<Map<String, Here>>(emptyMap())
    /** The regions that are on the phone. */
    val here: StateFlow<Map<String, Here>> = regions.asStateFlow()
    private val offered = MutableStateFlow<List<PackOffer>>(emptyList())
    /** The regions there are songs for, as of the last time the phone looked. */
    val offers: StateFlow<List<PackOffer>> = offered.asStateFlow()
    private val downloads = MutableStateFlow<Map<String, Getting>>(emptyMap())
    val getting: StateFlow<Map<String, Getting>> = downloads.asStateFlow()

    /** Songs in the pack that comes with the app. */
    val worldSongs: Int get() = world?.songs ?: 0
    val songs: Int get() = shelves.sumOf { it.songs }

    fun offer(region: String): PackOffer? = offered.value.firstOrNull { it.region == region }

    @Synchronized
    fun open() {
        if (opened) return
        opened = true
        world = try {
            // Read in place from the installed app.
            context.assets.openFd(WORLD).use { SongPack.open(FileInputStream(it.fileDescriptor).channel, it.startOffset, it.length) }
        } catch (e: IOException) { null }
        if (world == null) Log.w(TAG, "the song pack of the app cannot be read")
        offered.value = try { PackIndex.parse(index.readText()) } catch (_: IOException) { emptyList() }
        val found = HashMap<String, Here>()
        for (file in folder.listFiles().orEmpty().sortedBy { it.name }) {
            val region = PackIndex.regionOf(file.name) ?: continue
            val pack = SongPack.open(file)
            if (pack == null) { file.delete(); continue }
            found.put(region, Here(region, file, pack))?.file?.delete()
        }
        put(found)
    }

    /** Songs that several packs have are looked at in the first of them only. */
    private fun put(packs: Map<String, Here>) {
        var known = LongArray(0)
        shelves = (listOfNotNull(world) + packs.values.sortedBy { it.region }.map { it.pack }).map { pack ->
            val keys = LongArray(pack.songs) { pack.key(it) }
            val list = if (known.isEmpty()) null else IntArray(pack.songs) { it }.filter { known.binarySearch(keys[it]) < 0 }.toIntArray()
            known = (known + (list?.let { l -> LongArray(l.size) { keys[l[it]] } } ?: keys)).apply { sort() }
            SongSearch.Shelf(pack, list?.takeIf { it.size < pack.songs }, world = pack === world)
        }
        keys = known
        regions.value = packs
    }

    /** Whether one of the packs has the song with this [songKey]. */
    @Synchronized
    fun has(key: String): Boolean = keys.binarySearch(SongPack.keyOf(key)) >= 0

    // ---- Getting more ----

    /** Looks up which packs there are. */
    @Throws(IOException::class)
    fun refresh() {
        val text = download.text(SHOP + "index.json", 200_000)
        val list = PackIndex.parse(text)
        if (list.isEmpty()) throw IOException("no song packs on offer")
        val temp = File(folder, "index.json.new")
        temp.writeText(text)
        temp.renameTo(index)
        offered.value = list
    }

    /** Whether the list of regions is new enough to choose from. Otherwise tries to get it. */
    fun isFresh(): Boolean {
        if (offered.value.isNotEmpty() && System.currentTimeMillis() - index.lastModified() in 0..FRESH) return true
        return try { refresh(); true } catch (e: IOException) { Log.i(TAG, "list of song packs: ${e.message}"); false }
    }

    fun expect(region: String) = say(region, Getting.Waiting)

    /**
     * Makes sure the newest songs of [region] are on the phone, going on where an earlier try ended.
     *
     * @param network the one to use at the moment, or null for any
     * @return whether that is done. Otherwise it is worth another try later
     */
    fun bring(region: String, network: () -> Network?, stopped: () -> Boolean): Boolean {
        try {
            if (offer(region) == null) refresh()
            val offer = offer(region)
            if (offer == null || regions.value[region]?.file?.name == offer.file) return true.also { say(region, null) }
            val target = File(folder, offer.file)
            val part = File(target.path + Download.PART)
            // Parts of what is no longer on offer are of no use.
            folder.listFiles { f -> f.name.startsWith("$region-") && f.name.endsWith(Download.PART) && f != part }?.forEach { it.delete() }
            if (folder.usableSpace < offer.size - part.length() + SPARE) return true.also { say(region, Getting.NoSpace) }
            var said = -STEP
            say(region, Getting.Loading(part.length(), offer.size))
            val open = { url: URL -> network()?.openConnection(url) ?: url.openConnection() }
            val done = download.file(SHOP + offer.file, target, offer.size, offer.sha256, stopped, open) { bytes ->
                if (bytes - said >= STEP) { said = bytes; say(region, Getting.Loading(bytes, offer.size)) }
            }
            if (!done) return false.also { say(region, Getting.Waiting) }
            install(region, target)
            say(region, null)
            return true
        } catch (e: IOException) {
            Log.i(TAG, "songs for $region: ${e.message}")
            say(region, Getting.Interrupted)
            return false
        }
    }

    @Synchronized
    private fun install(region: String, file: File) {
        val pack = SongPack.open(file) ?: run { file.delete(); throw IOException("not a song pack") }
        val old = regions.value[region]
        put(regions.value + (region to Here(region, file, pack)))
        // Whoever is still reading the old one can finish: its pages stay until then.
        if (old != null && old.file != file) old.file.delete()
    }

    /** Takes the songs of [region] off the phone, and whatever part of them has arrived. */
    @Synchronized
    fun remove(region: String) {
        put(regions.value - region)
        folder.listFiles { f -> f.name.startsWith("$region-") }?.forEach { it.delete() }
        say(region, null)
    }

    private fun say(region: String, what: Getting?) = downloads.update { if (what == null) it - region else it + (region to what) }

    // ---- Looking inside ----

    /** Every song on the shelves whose title and artist have all of [words] in them, best known first. The numbers are for [song]. */
    inline fun find(words: List<String>, goOn: () -> Unit): LongArray {
        val shelves = shelves
        val found = LongArray(shelves.sumOf { it.songs })
        var count = 0
        for ((n, shelf) in shelves.withIndex()) for (i in 0 until shelf.songs) {
            if (i and 1023 == 0) goOn()
            val number = shelf.list?.get(i) ?: i
            if (words.isNotEmpty()) {
                val text = shelf.pack.song(number)?.let { "${it.title}\n${it.artist}" } ?: continue
                if (!words.all { text.contains(it, ignoreCase = true) }) continue
            }
            found[count++] = n.toLong() shl 32 or number.toLong()
        }
        return found.copyOf(count)
    }

    fun song(number: Long): PackSong? = shelves.getOrNull((number shr 32).toInt())?.pack?.song(number.toInt())

    private companion object {
        const val TAG = "SongGlow"
        const val WORLD = "library/world.pack"
        /** Where the packs are published, next to the source code of the program that makes them. */
        const val SHOP = "https://github.com/ganpatig/SongGlow/releases/download/songs/"
        const val FRESH = 3600_000L
        const val SPARE = 100L shl 20
        const val STEP = 1L shl 19
    }
}
