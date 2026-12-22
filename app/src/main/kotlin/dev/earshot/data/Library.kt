package dev.earshot.data

import android.content.Context
import dev.earshot.engine.Fingerprint
import dev.earshot.engine.PackIndex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The same song from different sources gets the same key. */
fun songKey(title: String, artist: String): String = dev.earshot.engine.songKey(title, artist)

/** A song the phone named by itself, and how many seconds into it the sound began. */
class Known(val song: Song, val offsetSeconds: Double)

/**
 * Songs the phone recognizes without any connection:
 *
 *  - *packs*: tens of thousands of songs that people listen to, in the world and in the regions someone chose
 *  - *heard*: pieces of songs this phone has come across, so your regulars are known next time
 */
class Library(context: Context, private val prefs: Prefs) {
    val packs = Packs(context)
    private val heard = HeardSongs(context)

    private val count = MutableStateFlow(0)
    /** How many different songs the phone can name by itself. */
    val size: StateFlow<Int> = count.asStateFlow()

    /** Call off the main thread. */
    fun open() {
        packs.open()
        heard.open()
        recount()
    }

    fun recount() { count.value = packs.songs + heard.keys().count { !packs.has(it) } }

    /** Names [print] if it is a piece that was heard before. */
    fun match(print: Fingerprint): Known? = heard.match(print)

    fun learn(song: Song, print: Fingerprint, offsetSeconds: Double) {
        if (!prefs.library) return
        heard.learn(song, print, offsetSeconds)
        recount()
    }

    /** Puts what was learned lately into its file. */
    fun save() = heard.save()

    fun forgetHeard() {
        heard.forget()
        recount()
    }

    /** Chooses the songs for [country] by itself, once for every country the phone gets to. Whoever removes them again keeps it that way. */
    fun settleIn(country: String) {
        val home = PackIndex.nearest(country, packs.offers.value.map { it.region }) ?: return
        if (home == prefs.homePack) return
        prefs.homePack = home
        if (home !in prefs.packs && prefs.packs.size < MOST_REGIONS) prefs.packs += home
    }

    companion object {
        /** Each one takes time to look through, every time a song plays. */
        const val MOST_REGIONS = 5
    }
}
