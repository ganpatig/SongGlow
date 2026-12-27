package dev.earshot.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import dev.earshot.Edition
import dev.earshot.engine.Pace
import kotlin.math.roundToInt
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the song fits on the lock screen. */
object LockPlace {
    /**
     * One UI keeps the bottom for the Now Bar and "Swipe to open", with the fingerprint sensor right above
     * them, so there the song goes above the sensor. Elsewhere it goes below the lock, as on a Pixel.
     */
    val onGalaxy = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    fun default(context: Context): Int {
        val screen = context.resources.displayMetrics
        return if (onGalaxy) (maxOf(screen.heightPixels, screen.widthPixels) / screen.density * 0.27f).roundToInt() else 46
    }
}

/** Every setting, readable from any thread. [changes] ticks whenever one of them changes. */
class Prefs(context: Context) {
    /** Still under the app's first name, as is the package. With another one an update would lose all settings. */
    private val store: SharedPreferences = context.getSharedPreferences("earshot", Context.MODE_PRIVATE)
    private val ticks = MutableStateFlow(0)
    val changes: StateFlow<Int> = ticks.asStateFlow()

    /** The main switch. */
    var enabled by flag("enabled", true)
    var setupDone by flag("setupDone", false)

    /** What the person has said yes to in the app itself, where it explains things first. Elsewhere Android's own questions do. */
    var agreedToListen by flag("agreedToListen", !Edition.EXPLAINS_FIRST)
    var agreedToDraw by flag("agreedToDraw", !Edition.EXPLAINS_FIRST)

    var lockScreen by flag("lockScreen", true)
    /** Keeps the song up, dimmed, while the screen is off. */
    var alwaysOn by flag("alwaysOn", true)
    var lockSearchButton by flag("lockSearchButton", true)
    /** Distance of the line on the lock screen and the Always On Display from the bottom edge, in dp. */
    var lockBottomDp by number("lockBottomDp", LockPlace.default(context))
    /** Start a search whenever the app is opened, for people who put it on a lock screen shortcut. */
    var searchOnOpen by flag("searchOnOpen", false)

    var cloud by flag("cloud", true)
    var cloudOnMobile by flag("cloudOnMobile", true)
    var deviceMusic by flag("deviceMusic", false)

    /** Also listen while the screen is on, at the price of Android's microphone icon. */
    var listenAwake by flag("listenAwake", false)
    var pauseInSaver by flag("pauseInSaver", true)
    var pace: Pace
        get() = Pace.entries.firstOrNull { it.name == paceName } ?: Pace.BALANCED
        set(value) { paceName = value.name }
    private var paceName by text("pace", Pace.BALANCED.name)

    /** Package of the music app songs open in, or empty until one is chosen. */
    var musicApp by text("musicApp", "")

    /** Whether the song library looks after itself: fetches new songs for this region, and learns by listening. */
    var library by flag("library", true)
    /** Two-letter country, or empty to follow the phone. */
    var region by text("region", "")
    /** The regions whose songs should be on the phone. */
    var packs: List<String>
        get() = packList.split(',').filter { it.length == 2 }
        set(value) { packList = value.joinToString(",") }
    private var packList by text("packs", "")
    /** The region that was last chosen without being asked, because the phone is there. */
    var homePack by text("homePack", "")
    var libraryUpdatedAt by time("libraryUpdatedAt")

    var historySeenAt by time("historySeenAt")
    /** When the last listening round ended, for showing that the app is alive. */
    var lastCheckAt by time("lastCheckAt")

    private var heldMs by time("heldMs")
    private var heldAt by time("heldAt")
    private var heldAnyway by flag("heldAnyway", false)

    /** Notes that the phone kept a check from running for [ms], with battery use [unrestricted] or not. */
    fun held(ms: Long, unrestricted: Boolean) {
        heldMs = ms + if (unrestricted == heldAnyway && isRecent(heldAt)) heldMs else 0
        heldAnyway = unrestricted
        heldAt = System.currentTimeMillis()
    }

    /** How long the phone lately kept the app from working with that battery setting, or 0 if that is not worth a word. */
    fun heldLately(unrestricted: Boolean): Long =
        if (unrestricted == heldAnyway && isRecent(heldAt) && heldMs >= WORTH_A_WORD) heldMs else 0

    private fun isRecent(at: Long) = System.currentTimeMillis() - at in 0..3 * 24 * 3600_000L

    private fun flag(key: String, default: Boolean) = setting({ getBoolean(key, default) }) { putBoolean(key, it) }
    private fun number(key: String, default: Int) = setting({ getInt(key, default) }) { putInt(key, it) }
    private fun text(key: String, default: String) = setting({ getString(key, default) ?: default }) { putString(key, it) }
    private fun time(key: String) = setting({ getLong(key, 0L) }) { putLong(key, it) }

    private fun <T> setting(read: SharedPreferences.() -> T, write: SharedPreferences.Editor.(T) -> Unit) =
        object : ReadWriteProperty<Prefs, T> {
            override fun getValue(thisRef: Prefs, property: KProperty<*>): T = store.read()
            override fun setValue(thisRef: Prefs, property: KProperty<*>, value: T) {
                if (store.read() == value) return
                store.edit { write(value) }
                ticks.value++
            }
        }

    private companion object {
        const val WORTH_A_WORD = 15 * 60_000L
    }
}
