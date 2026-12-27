package dev.earshot.listen

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import dev.earshot.BuildConfig
import dev.earshot.Edition
import dev.earshot.data.History
import dev.earshot.data.How
import dev.earshot.data.Library
import dev.earshot.data.Prefs
import dev.earshot.data.Song
import dev.earshot.data.SongFacts
import dev.earshot.data.songKey
import dev.earshot.engine.CloudSong
import dev.earshot.engine.Heard
import dev.earshot.engine.ListenPlanner
import dev.earshot.engine.LookupResult
import dev.earshot.engine.SignatureCodec
import dev.earshot.engine.SongLookup
import dev.earshot.surface.Actions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.LocalTime

/** The song that is playing nearby right now, as far as we know. */
data class Showing(
    val song: Song,
    /** Wall clock time it was named. */
    val at: Long,
    /** When it should be over, in [SystemClock.elapsedRealtime] time. */
    val endsAt: Long,
)

/** Progress of a search someone asked for. */
sealed interface Search {
    data object Idle : Search
    data object Listening : Search
    data class Found(val song: Song) : Search
    data class Nothing(val why: Why) : Search
    enum class Why {
        NO_MATCH, OFFLINE, BUSY, MIC_IN_USE, MIC_OFF, NO_PERMISSION,
        /** The phone does not know it, and looking songs up is switched off. */
        NOT_HERE,
        /** The same, and it may not use mobile data for it. */
        ON_WIFI,
    }
}

/** Why automatic listening is resting. */
enum class Resting {
    NO, SWITCHED_OFF, NO_PERMISSION, NOT_SET_UP, BATTERY_SAVER, LOW_BATTERY, SCREEN_ON, PHONE_PLAYING, IN_CALL, MIC_BUSY, MIC_OFF,
}

/**
 * Runs the show: wakes the phone for a moment when [ListenPlanner] says so, listens, and publishes what
 * was heard. Everything happens on one low-priority thread, and between rounds nothing runs at all.
 *
 * @param facts who completes songs, or null in an edition that has nobody to ask
 * @param cloud who names songs the phone does not know, or null likewise
 */
class Listener(
    private val app: Application,
    private val prefs: Prefs,
    private val history: History,
    private val library: Library,
    private val facts: SongFacts?,
    private val cloud: SongLookup?,
) {
    private val thread = HandlerThread("songglow", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val handler = Handler(thread.looper)
    private val planner = ListenPlanner(prefs.pace)
    private val recognizer = Recognizer(app, library, cloud ?: SongLookup { LookupResult.NoMatch })

    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private val audio = app.getSystemService(AudioManager::class.java)
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private val battery = app.getSystemService(BatteryManager::class.java)
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "songglow:listen").apply { setReferenceCounted(false) }

    private val _showing = MutableStateFlow<Showing?>(null)
    val showing: StateFlow<Showing?> = _showing.asStateFlow()
    private val _search = MutableStateFlow<Search>(Search.Idle)
    val search: StateFlow<Search> = _search.asStateFlow()
    private val _level = MutableStateFlow(0f)
    /** Loudness during a search, 0..1. */
    val level: StateFlow<Float> = _level.asStateFlow()
    private val _resting = MutableStateFlow(Resting.NOT_SET_UP)
    val resting: StateFlow<Resting> = _resting.asStateFlow()

    /** Whether there is something that allows the microphone while nobody is looking at the app: a service, a different one in each edition. */
    @Volatile var attached = false
        private set
    private var watching = false
    @Volatile private var cancel = false
    private var misses = 0
    private var busyUntil = 0L
    private var lastRetryAt = 0L
    private var othersSince = 0L
    /** When the next check is or was due, in [SystemClock.elapsedRealtime] time. */
    private var due = 0L
    /** The latest [due] that was missed by far, so that it counts only once. */
    private var missed = 0L

    // ---- Who is keeping us alive ----

    fun attach() { attached = true; refreshSoon() }

    fun detach() { attached = false; refreshSoon() }

    /** Whether the person wants SongGlow to listen by itself, and has allowed it. */
    val wanted: Boolean get() = prefs.enabled && prefs.agreedToListen && mayRecord()

    /**
     * It should be listening, but only a tap can get it going again. That is so after a restart in an edition without
     * an accessibility service to listen with: Android gives the microphone to an app that is on the screen, and lets it keep it.
     */
    val needsTap: Boolean get() = wanted && !attached
    /** The same, as it changes. */
    val tapNeeded: Flow<Boolean> = _resting.map { needsTap }.distinctUntilChanged()

    /** Settings changed, or a permission was granted. */
    fun refreshSoon() { handler.post(::refresh) }

    /** The screen went on or off. The system's own messages about that can be late, so whoever notices first may say so. */
    fun screenChanged() { handler.post { if (watching) poke(checkNow = false) } }

    private fun refresh() {
        planner.pace = prefs.pace
        if (attached && prefs.enabled) watch() else unwatch()
        val why = restingReason()
        _resting.value = why
        if (why == Resting.NO) schedule(SOON) else pause(why)
    }

    // ---- The clock ----

    private val alarm = AlarmManager.OnAlarmListener { noticeDelay(); check() }

    /**
     * Before Android 17 alarms are rationed, for all but the apps that may use the battery freely, and not every edition asks for
     * that. A phone lying still lets seven through in an hour. An app that nobody has opened for a day or two gets one or two an
     * hour, even while the phone is in use. That does not go for an app with a foreground service, but Android looks at what an
     * app is running only when something happens to it, and remembers it for ten minutes: see [signOfLife].
     */
    private val rationed = Build.VERSION.SDK_INT < 37 && !Edition.ASKS_FOR_BATTERY

    /** Runs when an alarm is overdue and the phone is awake anyway. It never wakes the phone. */
    private val overdue = Runnable { noticeDelay(); check() }

    /**
     * Sleeps until the next check. The alarm calls straight into this process, so no broadcast is sent and
     * nothing is held awake in between. Alarms like this need no permission. Android 17 has a version made for this that
     * also fires while the phone dozes; before that it needs battery use set to Unrestricted, which setup asks for where
     * it may. Elsewhere a second alarm helps out, which a dozing phone lets through every nine minutes or so.
     */
    private fun schedule(delayMs: Long) {
        val now = SystemClock.elapsedRealtime()
        val at = now + delayMs
        due = at
        alarms.cancel(alarm)
        if (Build.VERSION.SDK_INT >= 37) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, TAG, { handler.post(it) }, alarm)
        } else {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, TAG, alarm, handler)
            if (rationed) {
                // Spread out over the hour, or a dozing phone would use up its seven in the first ten minutes.
                val second = if (power.isDeviceIdleMode) maxOf(at, now + IDLE_GAP) else at
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, second, Actions.pending(app, Actions.CHECK))
                handler.removeCallbacks(overdue)
                handler.postDelayed(overdue, delayMs + SOON)
            }
        }
    }

    /** Makes Android notice that the app's service is running, so that it does not take the app for one that is no longer used. */
    private fun signOfLife() { if (rationed) app.sendBroadcast(Intent(app, Actions::class.java)) }

    /** The second alarm went off. Unless the phone dozes, the first one has already seen to everything. */
    fun rang() {
        wake.acquire(SOON)
        handler.post {
            if (!watching || SystemClock.elapsedRealtime() < due) return@post
            noticeDelay()
            check()
        }
    }

    private fun stopClock() {
        alarms.cancel(alarm)
        if (rationed) {
            alarms.cancel(Actions.pending(app, Actions.CHECK))
            handler.removeCallbacks(overdue)
        }
    }

    /**
     * A check that is long overdue means the phone had put the app on hold in the meantime, as Samsung's does with apps
     * that may not use the battery freely. The app's own screens mention it then.
     */
    private fun noticeDelay() {
        val late = SystemClock.elapsedRealtime() - due
        if (_resting.value != Resting.NO || due == missed || late < onHold) return
        missed = due
        prefs.held(late, power.isIgnoringBatteryOptimizations(app.packageName))
    }

    /** Stops the clock. Some reasons end with an event we are told about, the rest are looked at again later. */
    private fun pause(why: Resting) {
        when (why) {
            Resting.MIC_BUSY, Resting.IN_CALL -> schedule(60_000)
            Resting.MIC_OFF, Resting.LOW_BATTERY -> schedule(10 * 60_000)
            else -> stopClock()
        }
    }

    private fun restingReason(): Resting = when {
        !prefs.enabled -> Resting.SWITCHED_OFF
        !mayRecord() -> Resting.NO_PERMISSION
        !attached -> Resting.NOT_SET_UP
        prefs.pauseInSaver && power.isPowerSaveMode -> Resting.BATTERY_SAVER
        battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 1..LOW_BATTERY && !pluggedIn() -> Resting.LOW_BATTERY
        !unseen() -> Resting.SCREEN_ON
        audio.mode != AudioManager.MODE_NORMAL -> Resting.IN_CALL
        audio.isMusicActive -> Resting.PHONE_PLAYING
        othersRecord() -> Resting.MIC_BUSY
        else -> Resting.NO
    }

    /**
     * While the screen is on, Android shows a green microphone icon for as long as any app listens. Nobody wants that
     * popping up by itself all day, so checks are for when the screen is off.
     */
    private fun unseen() = prefs.listenAwake || !power.isInteractive

    /**
     * Stays out of the way of calls, voice messages and videos being recorded. Something that records for a
     * quarter of an hour on end is most likely a background feature, such as sound alerts, and Android lets us
     * listen next to it.
     */
    private fun othersRecord(): Boolean {
        if (audio.activeRecordingConfigurations.isEmpty()) { othersSince = 0; return false }
        val now = SystemClock.elapsedRealtime()
        if (othersSince == 0L) othersSince = now
        return now - othersSince < 15 * 60_000
    }

    private fun mayRecord() = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ---- Automatic rounds ----

    private fun check() {
        forgetIfOver()
        val why = restingReason()
        _resting.value = why
        if (why != Resting.NO) return pause(why)

        wake.acquire(MOST_AWAKE)
        signOfLife()
        // Deep asleep, a phone may ignore that and switch off before this check is through. Then this one carries on.
        schedule(IN_CASE)
        val before = _showing.value
        try {
            cancel = false
            val round = recognizer.listen(
                searching = false, mayAskCloud = ::mayLookUp, cancelled = { cancel || _search.value == Search.Listening }, micAllowed = ::unseen,
            )
            val heard = digest(round, searching = false)
            if (heard != null) {
                val wait = plan(heard)
                schedule(wait)
                debug { "${round.brief()}, next in ${wait / 1000} s" }
            } else debug { "${round.brief()}, resting: ${_resting.value}" }
            // The screen came on in the middle of it. Carries on once it is off again.
            if (round is Round.Cancelled && _search.value != Search.Listening) schedule(SOON)
        } catch (e: RuntimeException) {
            // One bad round must never stop the next one.
            Log.e(TAG, "round failed", e)
            schedule(plan(Heard.Sound))
        } finally {
            if (_showing.value === before) wake.release() else wake.acquire(ONTO_SCREEN)
        }
    }

    private fun plan(heard: Heard): Long {
        planner.pace = if (pluggedIn()) prefs.pace.quicker else prefs.pace
        val hour = LocalTime.now().hour
        return planner.after(heard, SystemClock.elapsedRealtime(), night = hour < 7 || hour >= 23)
    }

    private fun pluggedIn() = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0

    /** Files away what a round found. Returns null when there is nothing to plan from. */
    private fun digest(round: Round, searching: Boolean): Heard? {
        note(round)
        return when (round) {
            is Round.Quiet -> { nothingPlaying(); Heard.Quiet }
            is Round.NoMusic -> { nothingPlaying(); Heard.Sound }
            is Round.Named -> named(round, searching)
            is Round.Unnamed -> {
                misses = 0
                round.busyForSeconds?.let { busyUntil = SystemClock.elapsedRealtime() + it * 1000 }
                // Keep the fingerprint, so a song heard on the subway still makes it into the history.
                if (round.retryLater && asksOthers) history.wait(System.currentTimeMillis(), SignatureCodec.encode(round.print))
                forgetIfOver()
                if (round.retryLater) Heard.MusicOffline else Heard.UnknownMusic
            }
            is Round.NoMic -> {
                val why = if (round.blocked) Resting.MIC_OFF else Resting.MIC_BUSY
                _resting.value = why
                pause(why)
                null
            }
            is Round.Cancelled -> null
        }
    }

    private fun named(round: Round.Named, searching: Boolean): Heard.Song {
        misses = 0
        var song = history.save(round.song)
        val heardAt = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - round.startedAt)
        val how = if (searching) How.SEARCH else if (round.onDevice) How.ON_DEVICE else How.CLOUD
        history.addPlay(song, heardAt, how)

        val same = _showing.value?.song?.id == song.id
        // News replaces whatever an earlier search left on the screen.
        if (!searching && !same && _search.value != Search.Listening) _search.value = Search.Idle
        // Show it at once. Its cover and exact length can follow a moment later.
        _showing.value = Showing(song, heardAt, endsAt(song, round))
        if (searching && _search.value == Search.Listening) _search.value = Search.Found(song)
        if ((song.durationMs == null || song.artUrl == null) && mayGoOnline()) {
            facts?.complete(song)?.let {
                song = it
                _showing.value = Showing(song, heardAt, endsAt(song, round))
            }
        }
        if (!round.onDevice) library.learn(song, round.print, round.offsetSeconds)
        val ends = endsAt(song, round)
        scheduleForget(ends)
        return Heard.Song((ends - SystemClock.elapsedRealtime()).coerceAtLeast(0), same)
    }

    private fun endsAt(song: Song, round: Round.Named): Long {
        val length = song.durationMs ?: TYPICAL_SONG
        val position = (round.offsetSeconds * 1000).toLong().coerceIn(0, length)
        return maxOf(round.startedAt + length - position, SystemClock.elapsedRealtime() + 15_000)
    }

    private fun nothingPlaying() {
        val now = _showing.value ?: return
        // One miss mid-song may just be a quiet passage.
        if (++misses >= 2 || SystemClock.elapsedRealtime() > now.endsAt - 10_000) _showing.value = null
    }

    private val forget = Runnable { forgetIfOver() }

    private fun scheduleForget(endsAt: Long) {
        handler.removeCallbacks(forget)
        handler.postDelayed(forget, (endsAt + LINGER - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 500)
    }

    private fun forgetIfOver() {
        val now = _showing.value ?: return
        if (SystemClock.elapsedRealtime() > now.endsAt + LINGER) _showing.value = null
    }

    private fun note(round: Round) {
        if (round is Round.Cancelled && round.micMs < 300) return
        history.addUsage(
            LocalDate.now().toEpochDay(), round.micMs, round.lookups,
            song = round is Round.Named, local = (round as? Round.Named)?.onDevice == true,
        )
        prefs.lastCheckAt = System.currentTimeMillis()
    }

    // ---- Searches someone asked for ----

    /** Names whatever is playing right now. Progress appears in [search]. */
    fun search() {
        if (_search.value == Search.Listening) return
        _search.value = Search.Listening
        cancel = true // Ends any automatic round within a twentieth of a second.
        handler.postAtFrontOfQueue(::runSearch)
    }

    fun cancelSearch() {
        if (_search.value != Search.Listening) return
        cancel = true
        _search.value = Search.Idle
    }

    /** Clears a finished search so the button is ready again. */
    fun clearSearch() { if (_search.value != Search.Listening) _search.value = Search.Idle }

    private fun runSearch() {
        if (_search.value != Search.Listening) return
        stopClock()
        if (!mayRecord()) {
            _search.value = Search.Nothing(Search.Why.NO_PERMISSION)
            return
        }
        wake.acquire(MOST_AWAKE)
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
        var heard: Heard? = null
        try {
            cancel = false
            val round = recognizer.listen(
                searching = true,
                mayAskCloud = ::mayLookUp,
                cancelled = { cancel },
                onLevel = { _level.value = it },
            )
            heard = digest(round, searching = true)
            if (_search.value == Search.Listening) _search.value = outcome(round)
            // "No song found" and then an older song again would be confusing.
            if ((_search.value as? Search.Nothing)?.why in listOf(Search.Why.NO_MATCH, Search.Why.NOT_HERE)) _showing.value = null
        } catch (e: RuntimeException) {
            Log.e(TAG, "search failed", e)
            _search.value = Search.Nothing(Search.Why.NO_MATCH)
        } finally {
            _level.value = 0f
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val why = restingReason()
            _resting.value = why
            val wait = plan(heard ?: Heard.Sound)
            due = SystemClock.elapsedRealtime() + wait
            if (why == Resting.NO) schedule(wait) else pause(why)
            wake.acquire(ONTO_SCREEN)
        }
    }

    private inline fun debug(text: () -> String) { if (BuildConfig.DEBUG) Log.d(TAG, text()) }

    private fun Round.brief() = "${this::class.simpleName} after $micMs ms, $lookups lookups" +
        ((this as? Round.Named)?.let { ": ${it.song.title} (${if (it.onDevice) "library" else "online"}) at ${it.offsetSeconds.toInt()} s" } ?: "")

    private fun outcome(round: Round): Search = when (round) {
        is Round.Named -> Search.Found(_showing.value!!.song)
        is Round.Unnamed -> Search.Nothing(
            when {
                round.busyForSeconds != null -> Search.Why.BUSY
                !round.retryLater -> Search.Why.NO_MATCH
                !asksOthers -> Search.Why.NOT_HERE
                !online() -> Search.Why.OFFLINE
                !mayGoOnline() -> Search.Why.ON_WIFI
                else -> Search.Why.BUSY
            }
        )
        is Round.NoMic -> Search.Nothing(if (round.blocked) Search.Why.MIC_OFF else Search.Why.MIC_IN_USE)
        is Round.Cancelled -> Search.Idle
        else -> Search.Nothing(Search.Why.NO_MATCH)
    }

    // ---- The connection ----

    private fun capabilities() = network.getNetworkCapabilities(network.activeNetwork)

    private fun online() = capabilities()?.let {
        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } == true

    /** Whether songs that the phone does not know are looked up at all, now or later. */
    private val asksOthers get() = cloud != null && prefs.cloud

    /** Whether songs may be looked up over the connection there is. The settings also hold for a search that someone starts. */
    fun mayGoOnline(): Boolean =
        asksOthers && online() && (prefs.cloudOnMobile || capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true)

    private fun mayLookUp() = SystemClock.elapsedRealtime() >= busyUntil && mayGoOnline()

    /** Looks up fingerprints that were heard while offline. A few at a time, unhurried. */
    private fun retryWaiting() {
        val cloud = cloud ?: return
        val now = SystemClock.elapsedRealtime()
        if (!mayLookUp() || now - lastRetryAt < 20_000) return
        lastRetryAt = now
        val (id, at, bytes) = history.nextWaiting() ?: return completeEarlier()
        wake.acquire(MOST_AWAKE)
        try {
            val print = runCatching { SignatureCodec.decode(bytes) }.getOrNull()
            when (val result = print?.let(cloud::find)) {
                is LookupResult.Found -> if (!result.certain) history.doneWaiting(id) else {
                    var song = history.save(result.song.toSong())
                    if (song.durationMs == null) facts?.complete(song)?.let { song = it }
                    history.addPlay(song, at, How.LATER)
                    library.learn(song, print, result.song.offsetSeconds)
                    history.doneWaiting(id)
                }
                is LookupResult.Busy -> { busyUntil = now + (result.retryAfterSeconds ?: 120) * 1000; return }
                is LookupResult.Failed -> return
                LookupResult.NoMatch, null -> history.doneWaiting(id)
            }
        } finally {
            wake.release()
        }
        handler.postDelayed(retry, 21_000)
    }

    /** Fetches the covers of songs the phone named while it was offline. */
    private fun completeEarlier() {
        val facts = facts ?: return
        val songs = history.songsWithoutCover(4).ifEmpty { return }
        wake.acquire(MOST_AWAKE)
        try {
            for (song in songs) if (_search.value == Search.Listening || facts.complete(song) == null) return
        } finally {
            wake.release()
        }
        handler.postDelayed(retry, 21_000)
    }

    // ---- Things that change when to listen ----

    private fun watch() {
        if (watching) return
        watching = true
        val screen = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_BATTERY_OKAY)
        }
        // Exported because unlocking is announced by the system UI, an app of its own. Only the system can send these.
        app.registerReceiver(events, screen, null, handler, Context.RECEIVER_EXPORTED)
        audio.registerAudioPlaybackCallback(playback, handler)
        if (cloud != null) runCatching { network.registerDefaultNetworkCallback(connection, handler) }
        armMotion()
    }

    private fun unwatch() {
        if (!watching) return
        watching = false
        runCatching { app.unregisterReceiver(events) }
        audio.unregisterAudioPlaybackCallback(playback)
        if (cloud != null) runCatching { network.unregisterNetworkCallback(connection) }
        sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sensors.cancelTriggerSensor(motion, it) }
        stopClock()
    }

    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_ON) return poke(checkNow = false)
            forgetIfOver()
            planner.somewhereNew()
            poke(checkNow = prefs.listenAwake && planner.wantsCheckNow(SystemClock.elapsedRealtime(), looking = true))
        }
    }

    /** Looks again at whether we may listen, and either starts right away or picks the rhythm back up. */
    private fun poke(checkNow: Boolean) {
        noticeDelay()
        val was = _resting.value
        val why = restingReason()
        _resting.value = why
        when {
            why != Resting.NO -> pause(why)
            checkNow -> check()
            was != Resting.NO -> schedule(whenDue())
        }
    }

    /**
     * How long to wait now that the screen is off again. A short look at the phone changes nothing, so the old plan still
     * stands. After longer use that plan is overdue, and it is time to check soon.
     */
    private fun whenDue(): Long {
        val left = due - SystemClock.elapsedRealtime()
        return (if (_showing.value == null) left.coerceAtMost(prefs.pace.baseMs) else left).coerceAtLeast(AFTER_USE)
    }

    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            // Notification sounds come and go, so wait for things to settle.
            handler.removeCallbacks(settle)
            handler.postDelayed(settle, 1500)
        }
    }
    private val settle = Runnable { poke(checkNow = false) }

    private val connection = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return
            handler.removeCallbacks(retry)
            handler.postDelayed(retry, 3000)
        }
    }
    private val retry = Runnable { retryWaiting() }

    /** Fires once when the person starts walking or driving. The sensor hub watches for it at no real cost. */
    private val motion = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent) {
            handler.post {
                planner.somewhereNew()
                if (planner.wantsCheckNow(SystemClock.elapsedRealtime(), looking = false)) poke(checkNow = true)
                handler.postDelayed(::armMotion, 5 * 60_000L)
            }
        }
    }

    private fun armMotion() {
        if (watching) sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sensors.requestTriggerSensor(motion, it) }
    }

    private companion object {
        const val TAG = "SongGlow"
        const val SOON = 2_000L
        const val AFTER_USE = 1_500L
        const val IN_CASE = 60_000L
        /** Android may take three quarters longer over an alarm of this kind, which makes it seven in an hour. */
        const val IDLE_GAP = 5 * 60_000L
        /** Checks may be this late. Where the second alarm has to do, a night's sleep of the phone is no reason to complain. */
        val onHold = if (Build.VERSION.SDK_INT >= 37 || Edition.ASKS_FOR_BATTERY) 5 * 60_000L else 20 * 60_000L
        const val MOST_AWAKE = 45_000L
        /** News still has to get onto the Always On Display before the phone falls asleep again. */
        const val ONTO_SCREEN = 1000L
        /** How long a song stays on show after it should have ended. */
        const val LINGER = 45_000L
        const val TYPICAL_SONG = 210_000L
        const val LOW_BATTERY = 10
    }
}

fun CloudSong.toSong() = Song(
    key = songKey(title, artist), title = title, artist = artist, album = album, year = year, genre = genre, label = label,
    artUrl = artworkUrl, color = artworkColor, appleId = appleId, previewUrl = previewUrl, shareUrl = shareUrl,
)
