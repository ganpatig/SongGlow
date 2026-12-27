package dev.earshot

import android.app.Application
import android.content.Context
import android.telephony.TelephonyManager
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.imageLoader
import coil3.request.crossfade
import dev.earshot.data.History
import dev.earshot.data.Library
import dev.earshot.data.LibraryUpdate
import dev.earshot.data.Prefs
import dev.earshot.data.SongFacts
import dev.earshot.listen.Listener
import dev.earshot.surface.Surfaces
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

/** Holds the few long-lived parts of the app. */
class SongGlow : Application(), SingletonImageLoader.Factory {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var prefs: Prefs private set
    lateinit var history: History private set
    lateinit var library: Library private set
    lateinit var listener: Listener private set
    lateinit var surfaces: Surfaces private set
    /** Null in an edition that looks nothing up. */
    var facts: SongFacts? = null
        private set
    /** Set from inside the app only: the next time its screen comes up, look for a song right away. */
    var searchWanted = false

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        history = History(this)
        library = Library(this, prefs)
        facts = Edition.facts(this)
        listener = Listener(this, prefs, history, library, facts, Edition.lookup(this))
        surfaces = Surfaces(this)
        Edition.start(this)
        scope.launch(Dispatchers.IO) {
            history.tidy()
            library.open()
            LibraryUpdate.arrange(this@SongGlow)
        }
    }

    /** Settings changed, or what Android allows the app may have. Only for while it is on the screen. */
    fun refresh() {
        Edition.follow(this)
        listener.refreshSoon()
    }

    /** Two-letter country for the song library and the catalogue: the chosen one, else the network's, else the language's. */
    fun country(): String {
        prefs.region.ifBlank { null }?.let { return it }
        val phone = getSystemService(TelephonyManager::class.java)
        val found = sequenceOf(phone?.networkCountryIso, phone?.simCountryIso, Locale.getDefault().country)
        // It becomes part of web addresses, so nothing but two plain letters will do.
        return found.map { it?.uppercase(Locale.ROOT) }.firstOrNull { it?.length == 2 && it.all { c -> c in 'A'..'Z' } } ?: "US"
    }

    /** Forgets every song that was heard, and with them what the library learned from listening and the covers on the phone. */
    fun clearHistory() {
        scope.launch(Dispatchers.IO) {
            history.clear()
            library.forgetHeard()
            imageLoader.memoryCache?.clear()
            imageLoader.diskCache?.clear()
        }
    }

    fun forgetHeard() { scope.launch(Dispatchers.IO) { library.forgetHeard() } }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .crossfade(true)
        .components { with(Edition) { addCovers() } }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("artwork")).maxSizeBytes(80L * 1024 * 1024).build() }
        .build()
}

val Context.songGlow: SongGlow get() = applicationContext as SongGlow
