package dev.earshot.surface

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.service.quicksettings.TileService
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dev.earshot.SongGlow
import dev.earshot.data.Song
import dev.earshot.songGlow
import dev.earshot.listen.EarService
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the tile and the widget, for those who have added them, in step with what is playing. */
class Surfaces(private val app: SongGlow) {
    init {
        // Up to version 1.2 there were notifications. This takes away what an update may have left behind.
        with(app.getSystemService(NotificationManager::class.java)) { cancelAll(); notificationChannels.forEach { deleteNotificationChannel(it.id) } }
        app.scope.launch {
            combine(app.listener.showing, app.listener.search, app.listener.resting, app.history.changes) { _, _, _, _ -> }.collect {
                TileService.requestListeningState(app, ComponentName(app, SongTile::class.java))
                SongWidget.updateAll(app)
            }
        }
    }

    companion object {
        suspend fun artwork(context: Context, song: Song, size: Int): Bitmap? {
            val request = ImageRequest.Builder(context).data(song.artUrl ?: return null).size(size).allowHardware(false).build()
            return (context.imageLoader.execute(request) as? SuccessResult)?.image?.toBitmap()
        }
    }
}

/** Buttons pressed on the widget. */
class Actions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.songGlow
        when (intent.action) {
            FAVORITE -> {
                val id = intent.getLongExtra(EXTRA_SONG, 0)
                app.history.song(id)?.let { app.history.setFavorite(id, !it.isFavorite) }
            }
            SEARCH -> if (EarService.running) app.listener.search()
        }
    }

    companion object {
        const val FAVORITE = "dev.earshot.FAVORITE"
        const val SEARCH = "dev.earshot.SEARCH_NOW"
        private const val EXTRA_SONG = "song"

        fun pending(context: Context, action: String, song: Long = 0): PendingIntent = PendingIntent.getBroadcast(
            context, (song % 100_000).toInt(), Intent(context, Actions::class.java).setAction(action).putExtra(EXTRA_SONG, song),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
