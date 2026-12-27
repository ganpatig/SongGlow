package dev.earshot.music

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import dev.earshot.data.How
import dev.earshot.data.Song
import dev.earshot.data.songKey
import dev.earshot.songGlow
import dev.earshot.engine.Vetted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Adds songs played in music apps on this phone to the history. Optional and off until switched on.
 *
 * Android only tells an app what is playing if it has notification access. The notifications themselves
 * are never read: the manifest asks the system not to deliver any.
 */
class DeviceMusic : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())
    private val sessions by lazy { getSystemService(MediaSessionManager::class.java) }
    private val watched = HashMap<MediaController, MediaController.Callback>()
    /** For each app, the song being timed or already counted. */
    private val timing = HashMap<String, Pair<String, Runnable>>()
    private var settings: Job? = null

    private val changed = MediaSessionManager.OnActiveSessionsChangedListener { watch(it.orEmpty()) }

    override fun onListenerConnected() {
        settings?.cancel()
        settings = songGlow.scope.launch {
            var on = false
            songGlow.prefs.changes.collect {
                if (songGlow.prefs.deviceMusic == on) return@collect
                on = !on
                if (on) start() else stop()
            }
        }
    }

    override fun onListenerDisconnected() { settings?.cancel(); stop() }
    override fun onDestroy() { settings?.cancel(); stop(); super.onDestroy() }

    private fun start() {
        val me = ComponentName(this, DeviceMusic::class.java)
        try {
            sessions.addOnActiveSessionsChangedListener(changed, me, main)
            watch(sessions.getActiveSessions(me))
        } catch (e: SecurityException) {
            Log.w("SongGlow", "not allowed to see what is playing", e)
        }
    }

    private fun stop() {
        sessions.removeOnActiveSessionsChangedListener(changed)
        watch(emptyList())
    }

    private fun watch(now: List<MediaController>) {
        for ((controller, callback) in watched) controller.unregisterCallback(callback)
        watched.clear()
        main.removeCallbacksAndMessages(null)
        timing.clear()
        for (controller in now.filter { MusicApps.isMusicPlayer(this, it.packageName) }) {
            val callback = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) = consider(controller)
                override fun onPlaybackStateChanged(state: PlaybackState?) = consider(controller)
            }
            controller.registerCallback(callback, main)
            watched[controller] = callback
            consider(controller)
        }
    }

    /** A song counts once it has played for half a minute, so skipping through a list adds nothing. */
    private fun consider(controller: MediaController) {
        val song = playing(controller)
        val before = timing[controller.packageName]
        if (song != null && song.key == before?.first) return
        before?.let { main.removeCallbacks(it.second) }
        timing.remove(controller.packageName)
        if (song == null) return
        val count = Runnable { if (playing(controller)?.key == song.key) note(song) }
        timing[controller.packageName] = song.key to count
        main.postDelayed(count, HEARD_AFTER)
    }

    private fun playing(controller: MediaController): Song? {
        if (controller.playbackState?.state != PlaybackState.STATE_PLAYING) return null
        val data = controller.metadata ?: return null
        val title = Vetted.text(data.getString(MediaMetadata.METADATA_KEY_TITLE)) ?: return null
        val artist = Vetted.text(data.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: data.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)) ?: return null
        val length = data.getLong(MediaMetadata.METADATA_KEY_DURATION)
        // Podcasts, audiobooks and adverts are not songs.
        if (length !in 45_000..15 * 60_000) return null
        return Song(
            key = songKey(title, artist), title = title, artist = artist, durationMs = length,
            album = Vetted.text(data.getString(MediaMetadata.METADATA_KEY_ALBUM)),
            artUrl = Vetted.cover(data.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)),
        )
    }

    private fun note(song: Song) {
        val app = songGlow
        app.scope.launch(Dispatchers.IO) {
            val saved = app.history.save(song)
            app.history.addPlay(saved, System.currentTimeMillis() - HEARD_AFTER, How.THIS_PHONE)
            if (saved.artUrl == null && app.listener.mayGoOnline()) app.facts?.complete(saved)
        }
    }

    companion object {
        private const val HEARD_AFTER = 30_000L

        fun isAllowed(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(context, DeviceMusic::class.java))

        /** The system screen with the switch for this. */
        fun permissionScreen(context: Context): Intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(context, DeviceMusic::class.java).flattenToString())
    }
}
