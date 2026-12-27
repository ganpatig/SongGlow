package dev.earshot.surface

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageView
import android.widget.TextView
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.target
import coil3.toBitmap
import dev.earshot.BuildConfig
import dev.earshot.Edition
import dev.earshot.R
import dev.earshot.data.Song
import dev.earshot.songGlow
import dev.earshot.listen.Search
import dev.earshot.music.MusicApps
import kotlin.math.PI
import kotlin.math.cos
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The line near the bottom of the lock screen and the Always On Display: the song that is playing or, on the
 * lock screen, "Tap to see what's playing". Tapping a song there opens a small card with its artwork, a heart
 * and a play button.
 *
 * On the lock screen it steps aside the moment a finger lands anywhere else (swiping to unlock, pulling down
 * the shade, typing a PIN).
 */
@SuppressLint("InflateParams", "ClickableViewAccessibility")
class LockLine(private val service: AccessibilityService) {
    private enum class Place { LOCK_SCREEN, ALWAYS_ON }

    private val app = service.songGlow
    private val windows = service.getSystemService(WindowManager::class.java)
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)
    private val displays = service.getSystemService(DisplayManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var scope: CoroutineScope? = null

    private val root: View = LayoutInflater.from(service).inflate(R.layout.lock_line, null)
    private val line: View = root.findViewById(R.id.line)
    private val icon: ImageView = root.findViewById(R.id.icon)
    private val title: TextView = root.findViewById(R.id.title)
    private val artist: TextView = root.findViewById(R.id.artist)
    private val card: View = root.findViewById(R.id.card)
    private val art: ImageView = root.findViewById(R.id.art)
    private val cardTitle: TextView = root.findViewById(R.id.card_title)
    private val cardArtist: TextView = root.findViewById(R.id.card_artist)
    private val heart: ImageView = root.findViewById(R.id.heart)
    private val play: ImageView = root.findViewById(R.id.play)

    /** Where the line is right now, or null while it isn't up. */
    private var up: Place? = null
    /** Something else is in front: the PIN pad, the camera, a call. */
    private var covered = false
    private var coveredAt = 0L
    private var touchedAway = false
    /** Something of this app's own is in front for a moment. When it goes, Android announces the app behind the lock screen. */
    private var passingUntil = 0L
    /** The keyguard itself takes a moment to notice that it was opened, so this follows what the system announces. */
    private var unlocked = !keyguard.isKeyguardLocked
    /** Whether the screen was in use the last time we looked. */
    private var awake = power.isInteractive
    private var watching = false
    private var glances = 0
    /** The screen just came on, and it isn't clear yet whether that led to the lock screen or straight past it. */
    private var settling = false
    private var open = false
    /** A search was started from here, so its result opens as a card. */
    private var asked = false
    private var song: Song? = null
    private var artFor: Any? = null
    /** What the Always On Display says right now. */
    private var said: Pair<String, String>? = null
    private var fadeFrom = 0L
    private var breathing = false

    private val cpu = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "songglow:paint").apply { setReferenceCounted(false) }
    private val pen = runCatching { power.newWakeLock(DRAW_WAKE_LOCK, "songglow:draw").apply { setReferenceCounted(false) } }.getOrNull()

    /**
     * Android doesn't count a touch on this window as one on the lock screen, which goes dark about ten seconds after it
     * came on. Holding the screen for a moment and letting go starts that time anew.
     */
    @Suppress("DEPRECATION") // What replaces it belongs to a window, and this one is better left alone.
    private val lit = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "songglow:touch").apply { setReferenceCounted(false) }

    /** What SystemUI calls the lock screen when it comes to the front, in the phone's own language. The second is One UI's. */
    private val lockScreenNames by lazy { systemNames("accessibility_desc_lock_screen", "ksh_group_system_lock_screen") }

    /**
     * The lock screen shares its window with the notification shade. Outside One UI, the window as a whole goes by that
     * name when it comes back to the front, once an app that covered the lock screen has closed.
     */
    private val wholeNames by lazy {
        if (systemNames("ksh_group_system_lock_screen").isEmpty()) systemNames("accessibility_desc_notification_shade") else emptySet()
    }

    /**
     * What it calls the things that can slide over the lock screen by themselves. The notification shade is not among
     * them: it is announced every time the phone locks, whether it is open or not, and opening it takes a touch, which
     * hides the line anyway.
     */
    private val coverNames by lazy {
        systemNames("keyguard_accessibility_pin_unlock", "keyguard_accessibility_password_unlock", "keyguard_accessibility_pattern_unlock")
    }

    @SuppressLint("DiscouragedApi") // These belong to another app, so there is no R class to use.
    private fun systemNames(vararg names: String): Set<String> = runCatching {
        val r = service.packageManager.getResourcesForApplication(SYSTEM_UI)
        names.mapNotNull { name -> r.getIdentifier(name, "string", SYSTEM_UI).takeIf { it != 0 }?.let { r.getString(it) } }.toSet()
    }.getOrDefault(emptySet())

    fun open() {
        line.setOnClickListener {
            if (song != null) { touched(); return@setOnClickListener toggleCard() }
            asked = true
            touched(LONGEST_SEARCH)
            if (app.listener.attached) return@setOnClickListener app.listener.search()
            passingUntil = SystemClock.elapsedRealtime() + 4000
            Edition.searchFrom(service)
        }
        card.setOnClickListener { song?.let { stepAside(); OpenActivity.showSong(service, it) } }
        heart.setOnClickListener {
            touched()
            song?.let { s -> app.history.setFavorite(s.id, app.history.song(s.id)?.isFavorite != true) }
        }
        play.setOnClickListener { song?.let { stepAside(); OpenActivity.playSong(service, it) } }
        root.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                if (open) toggleCard() else { touchedAway = true; place() }
            }
            false
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // Unlocking is announced by the system UI, an app of its own, so this has to be open to others. Only the system
        // can send any of these.
        service.registerReceiver(screen, filter, Context.RECEIVER_EXPORTED)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { s ->
            s.launch {
                combine(app.listener.showing, app.listener.search, app.listener.tapNeeded, app.prefs.changes, app.history.changes) { _, _, _, _, _ -> }.collect { place() }
            }
        }
        watch(!unlocked)
        place()
    }

    fun close() {
        scope?.cancel()
        runCatching { service.unregisterReceiver(screen) }
        watch(false)
        main.removeCallbacksAndMessages(null)
        detach()
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            debug { intent.action!! }
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> look()
                // While the phone is in use this is the first we hear of it, and by now the screen may be back on.
                Intent.ACTION_SCREEN_OFF -> { if (!watching) fellAsleep(); look() }
                Intent.ACTION_USER_PRESENT -> if (power.isInteractive) {
                    unlocked = true
                    settled()
                    open = false
                    asked = false
                    watch(false)
                    detach()
                }
            }
        }
    }

    /**
     * The messages above wait until every app is done with the previous one, which can take seconds when the screen goes
     * off and on again. The display reports at once.
     */
    private val display = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(id: Int) { if (id == Display.DEFAULT_DISPLAY) look() }
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
    }

    /** Notices that the screen went on or off. */
    private fun look() {
        if (power.isInteractive == awake) return
        if (awake) fellAsleep() else wokeUp()
    }

    private fun fellAsleep() {
        debug { "fell asleep" }
        awake = false
        unlocked = false
        covered = false
        open = false
        asked = false
        settled()
        watch(true)
        glances = 12
        main.removeCallbacks(glance)
        main.postDelayed(glance, 500)
        app.listener.screenChanged()
        place()
    }

    private fun wokeUp() {
        debug { "woke up" }
        awake = true
        main.removeCallbacks(glance)
        // A call or an alarm can be in front before the screen is even on.
        if (SystemClock.elapsedRealtime() - coveredAt > 3000) covered = false
        touchedAway = false
        settling = true
        main.postDelayed(settle, 350)
        app.listener.screenChanged()
    }

    /**
     * A screen that comes back on within a few seconds never left its normal state, so the display has nothing to report
     * either. Runs only while the phone is still up anyway.
     */
    private val glance = object : Runnable {
        override fun run() {
            look()
            if (!awake && --glances > 0) main.postDelayed(this, 500)
        }
    }

    private val settle = Runnable {
        settling = false
        if (!keyguard.isKeyguardLocked) watch(false)
        place()
    }

    private fun settled() {
        settling = false
        main.removeCallbacks(settle)
    }

    /** Only follows the display and what is in front while the phone is locked, so the app stays asleep while it is being used. */
    private fun watch(on: Boolean) {
        if (on != watching) {
            watching = on
            if (on) displays.registerDisplayListener(display, main) else displays.unregisterDisplayListener(display)
        }
        val info = service.serviceInfo ?: return
        val types = if (on) AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED else 0
        if (info.eventTypes == types) return
        info.eventTypes = types
        service.serviceInfo = info
    }

    fun onWindow(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.packageName == service.packageName) return
        if (event.contentChangeTypes == AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED) return
        debug { "window: ${event.packageName} ${event.className}, full screen ${event.isFullScreen}" }
        if (event.packageName == SYSTEM_UI) {
            // The only text that is ever looked at: what the lock screen calls the thing it is showing.
            val name = event.text.firstOrNull()?.toString() ?: return
            val back = name in lockScreenNames || covered && event.contentChangeTypes == 0 && name in wholeNames
            if (back) { covered = false; touchedAway = false } else if (name in coverNames) cover() else return
        } else {
            // Whatever covers the lock screen fills the screen. Phone makers also put small windows of their own on it,
            // and those leave the song alone. Should one slip through that doesn't, getting to it takes a touch, and a
            // touch anywhere else hides the line too.
            if (!event.isFullScreen || PART_OF_LOCK_SCREEN.any { event.packageName?.startsWith(it) == true }) return
            if (SystemClock.elapsedRealtime() < passingUntil) return
            // Some home screens announce themselves once more as the screen goes off. There is no lock screen yet that
            // they could cover.
            if (!keyguard.isKeyguardLocked) return
            cover()
        }
        place()
    }

    private fun cover() {
        covered = true
        coveredAt = SystemClock.elapsedRealtime()
    }

    /** Puts up, updates or takes down the line so it matches what is going on. */
    private fun place() {
        debug { "place: awake $awake, locked ${keyguard.isKeyguardLocked}, settling $settling, covered $covered, touched away $touchedAway, unlocked $unlocked" }
        look()
        if (settling) return
        val prefs = app.prefs
        song = app.listener.showing.value?.takeIf { SystemClock.elapsedRealtime() < it.endsAt + 60_000 }?.let { app.history.song(it.song.id) ?: it.song }
        when {
            !prefs.enabled || !prefs.lockScreen -> detach()
            // Also while the screen is dark altogether, so that the song is there once the Always On Display comes on.
            !awake -> song?.takeIf { prefs.alwaysOn }?.let(::showDimmed) ?: detach()
            covered || touchedAway || unlocked || !keyguard.isKeyguardLocked -> detach()
            else -> showOnLockScreen()
        }
    }

    /**
     * The song on the Always On Display. Every change gets a new window: while its Always On Display is up, One UI
     * only lets the first picture of a window through.
     */
    private fun showDimmed(song: Song) {
        val words = song.title to song.artist
        if (up == Place.ALWAYS_ON && said == words) return
        detach()
        said = words
        // The shadow is for phones that keep their wallpaper on the Always On Display.
        write(song, null, ink = 0xCCFFFFFF.toInt(), shadow = true)
        root.alpha = 1f
        icon.alpha = 1f
        card.visibility = View.GONE
        line.visibility = View.VISIBLE
        wakePen()
        attach(Place.ALWAYS_ON)
    }

    private fun showOnLockScreen() {
        val search = app.listener.search.value
        val text = when {
            search == Search.Listening -> service.getString(R.string.identifying)
            search is Search.Nothing -> service.getString(search.why.message)
            song != null -> null
            app.listener.needsTap -> service.getString(R.string.tap_to_resume)
            app.prefs.lockSearchButton -> service.getString(R.string.tap_to_see)
            else -> return detach()
        }
        if (text != null) song = null
        if (asked && search is Search.Found) { asked = false; open = true; touched() }

        val light = wallpaperIsLight()
        write(song, text, ink = if (light) Color.BLACK else Color.WHITE, shadow = !light)
        if (song == null) open = false
        song?.let(::fillCard)
        card.visibility = if (open) View.VISIBLE else View.GONE
        line.visibility = if (open) View.GONE else View.VISIBLE
        breathing = search == Search.Listening
        if (up == null) fadeFrom = SystemClock.uptimeMillis()
        attach(Place.LOCK_SCREEN)
        main.removeCallbacks(frame)
        frame.run()

        if (search is Search.Nothing) {
            main.removeCallbacks(clear)
            main.postDelayed(clear, 3500)
        }
    }

    private fun write(song: Song?, text: String?, ink: Int, shadow: Boolean) {
        for (t in listOf(title, artist)) {
            t.setTextColor(ink)
            t.setShadowLayer(if (shadow) 6f else 0f, 0f, 1f, 0x99000000.toInt())
        }
        icon.imageTintList = ColorStateList.valueOf(ink)
        title.text = text ?: song?.title
        artist.text = song?.artist
        artist.visibility = if (song == null) View.GONE else View.VISIBLE
        line.contentDescription = song?.let { service.getString(R.string.song_by, it.title, it.artist) } ?: text
    }

    private val clear = Runnable { app.listener.clearSearch() }

    /** Keeps the screen on for [ms], and then for as long as after any touch. */
    private fun touched(ms: Long = 500) = lit.acquire(ms)

    /** Makes room for the PIN pad, which comes up next. */
    private fun stepAside() {
        touched()
        open = false
        touchedAway = true
        place()
    }

    private fun toggleCard() {
        open = !open && song != null
        place()
    }

    private fun fillCard(s: Song) {
        cardTitle.text = s.title
        cardArtist.text = s.artist
        heart.setImageResource(if (s.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart)
        heart.contentDescription = service.getString(if (s.isFavorite) R.string.remove_favorite else R.string.add_favorite)
        if (open) MusicApps.chosen(service, app.prefs.musicApp)?.let { play.contentDescription = service.getString(R.string.play_in, it.name) }
        val cover = Edition.cover(s)
        if (!open || artFor == cover) return
        artFor = cover
        art.setImageResource(R.drawable.art_placeholder)
        if (cover != null) service.imageLoader.enqueue(
            ImageRequest.Builder(service).data(cover).size(240).allowHardware(false)
                .target(onSuccess = { if (artFor == cover) art.setImageBitmap(it.toBitmap()) }).build()
        )
    }

    /**
     * Fades the line in, and lets the icon breathe during a search. Stepped by hand because One UI stops the
     * animators of apps it counts as being in the background, and this one would then never become visible.
     */
    private val frame = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            root.alpha = ((now - fadeFrom) / 220f).coerceIn(0f, 1f)
            icon.alpha = if (breathing) 0.675f + 0.325f * cos(now / 650.0 * PI).toFloat() else 1f
            if (root.alpha < 1f || breathing) main.postDelayed(this, 16)
        }
    }

    private fun attach(where: Place) {
        val old = if (up == null) null else root.layoutParams as WindowManager.LayoutParams
        if (up == where && old?.y == bottom()) return
        val new = params(where)
        try {
            if (old == null) windows.addView(root, new) else windows.updateViewLayout(root, new)
            up = where
        } catch (_: WindowManager.BadTokenException) {
            // The service is on its way out.
        }
    }

    private fun bottom() = (app.prefs.lockBottomDp * service.resources.displayMetrics.density).toInt()

    private fun params(where: Place): WindowManager.LayoutParams {
        val dimmed = where == Place.ALWAYS_ON
        val touch = if (dimmed) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or touch,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = bottom()
            title = "SongGlow"
            fitInsetsTypes = 0
            if (!dimmed) return@apply
            // Each song sits a little differently, so that the same pixels don't light up night after night.
            val dp = service.resources.displayMetrics.density
            x = (Random.nextInt(-5, 6) * dp).toInt()
            y += (Random.nextInt(-3, 4) * dp).toInt()
            // Lets One UI draw this window while its Always On Display is up. Part of Samsung's own toolkit, and on other
            // phones neither there nor needed.
            runCatching { javaClass.getMethod("semAddExtensionFlags", Int::class.javaPrimitiveType).invoke(this, SAMSUNG_DOZE_MODE) }
        }
    }

    private fun detach() {
        main.removeCallbacks(frame)
        said = null
        if (up == null) return
        up = null
        if (!awake) wakePen()
        runCatching { windows.removeViewImmediate(root) }
    }

    /** A dozing screen keeps its old picture until its own clock moves on. This has it take a new one right away. */
    private fun wakePen() {
        cpu.acquire(1500)
        pen?.acquire(1500)
    }

    private inline fun debug(text: () -> String) { if (BuildConfig.DEBUG) Log.d("SongGlow", "line: " + text()) }

    private fun wallpaperIsLight(): Boolean {
        val manager = service.getSystemService(WallpaperManager::class.java)
        val colors = manager.getWallpaperColors(WallpaperManager.FLAG_LOCK) ?: manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
        return colors != null && colors.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0
    }

    private companion object {
        const val SYSTEM_UI = "com.android.systemui"

        /** A search listens for up to twelve seconds. */
        const val LONGEST_SEARCH = 13_000L

        /** PowerManager.DRAW_WAKE_LOCK: open to every app, but left out of the documentation. */
        const val DRAW_WAKE_LOCK = 0x80
        /** WindowManager.LayoutParams.EXTENSION_FLAG_DOZE_MODE on One UI. */
        const val SAMSUNG_DOZE_MODE = 0x40000

        /** One UI draws parts of its lock screen, such as the fingerprint icon and widgets, from separate apps. */
        val PART_OF_LOCK_SCREEN = listOf(
            "com.samsung.android.biometrics", "com.samsung.android.app.aodservice", "com.samsung.android.dynamiclock",
            "com.samsung.android.facewidget", "com.samsung.android.app.cocktailbarservice", "com.sec.android.app.launcher",
        )
    }
}

/** How each way a search can come up empty is put to the person. */
val Search.Why.message: Int
    get() = when (this) {
        Search.Why.NO_MATCH -> R.string.no_match
        Search.Why.OFFLINE -> R.string.no_connection
        Search.Why.BUSY -> R.string.lookup_busy
        Search.Why.MIC_IN_USE -> R.string.mic_in_use
        Search.Why.MIC_OFF -> R.string.mic_off
        Search.Why.NO_PERMISSION -> R.string.mic_permission
        Search.Why.NOT_HERE -> R.string.not_here
        Search.Why.ON_WIFI -> R.string.on_wifi
    }
