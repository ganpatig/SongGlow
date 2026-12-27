package dev.earshot.surface

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import dev.earshot.MainActivity
import dev.earshot.R
import dev.earshot.data.Song
import dev.earshot.songGlow
import dev.earshot.listen.Search
import dev.earshot.music.MusicApps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** The Quick Settings tile: shows the last song, and names a new one when tapped. Holding it opens the history. */
class SongTile : TileService() {
    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        val app = songGlow
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { s ->
            s.launch {
                combine(app.listener.showing, app.listener.search, app.listener.tapNeeded, app.history.changes) { showing, search, _, _ -> showing to search }.collect { (showing, search) ->
                    val last = showing?.song ?: app.history.latest()?.song
                    val tile = qsTile ?: return@collect
                    tile.state = if (search == Search.Listening) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    when {
                        search == Search.Listening -> tile.say(getString(R.string.identifying_short), null)
                        search is Search.Nothing -> tile.say(getString(R.string.app_name), getString(search.why.message))
                        app.listener.needsTap -> tile.say(getString(R.string.app_name), getString(R.string.tap_to_resume))
                        last != null -> tile.say(last.title, last.artist)
                        else -> tile.say(getString(R.string.app_name), getString(R.string.tile_hint))
                    }
                    tile.updateTile()
                    if (search is Search.Nothing) { delay(4000); app.listener.clearSearch() }
                }
            }
        }
    }

    private fun Tile.say(text: String, below: String?) { label = text; subtitle = below; contentDescription = listOfNotNull(text, below).joinToString() }

    override fun onStopListening() { scope?.cancel(); scope = null }

    @SuppressLint("StartActivityAndCollapseDeprecated") // Only on Android 13, which has nothing else.
    override fun onClick() {
        if (songGlow.listener.attached) return songGlow.listener.search()
        // Without a service that allows more, Android only lets the open app listen.
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(OpenActivity.pendingSearch(this))
        else @Suppress("DEPRECATION") startActivityAndCollapse(OpenActivity.search(this))
    }
}

/** The home screen widget: latest song, a heart, and a button to name what is playing. */
class SongWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = updateAll(context)

    companion object {
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SongWidget::class.java))
            if (ids.isEmpty()) return
            val app = context.songGlow
            app.scope.launch {
                val showing = app.listener.showing.value
                val play = if (showing == null) app.history.latest() else null
                val song = showing?.let { app.history.song(it.song.id) ?: it.song } ?: play?.song
                val search = app.listener.search.value
                val art = song?.let { Surfaces.artwork(context, it, 200) }
                val wide = views(context, R.layout.widget_wide, song, search, showing != null).apply {
                    if (art != null) setImageViewBitmap(R.id.art, art) else setImageViewResource(R.id.art, R.drawable.art_placeholder)
                }
                val small = views(context, R.layout.widget_small, null, search, showing != null)
                manager.updateAppWidget(ids, RemoteViews(mapOf(SizeF(40f, 40f) to small, SizeF(200f, 48f) to wide)))
            }
        }

        private fun views(context: Context, layout: Int, song: Song?, search: Search, live: Boolean) = RemoteViews(context.packageName, layout).apply {
            setOnClickPendingIntent(R.id.search, if (context.songGlow.listener.attached) Actions.pending(context, Actions.SEARCH) else OpenActivity.pendingSearch(context))
            setImageViewResource(R.id.search, if (search == Search.Listening) R.drawable.ic_wave else R.drawable.ic_note)
            if (layout == R.layout.widget_small) return@apply
            val text = when {
                search == Search.Listening -> context.getString(R.string.identifying) to ""
                search is Search.Nothing -> context.getString(search.why.message) to ""
                context.songGlow.listener.needsTap -> context.getString(R.string.tap_to_resume) to ""
                song == null -> context.getString(R.string.tap_to_see) to ""
                else -> song.title to song.artist
            }
            // A message may need the room that a song gives to its artist and the heart.
            val named = text.second.isNotEmpty()
            setInt(R.id.title, "setMaxLines", if (named) 1 else 2)
            setTextViewText(R.id.title, text.first)
            setTextViewText(R.id.artist, text.second)
            setViewVisibility(R.id.artist, if (named) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.live, if (live && named) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.heart, if (named) View.VISIBLE else View.GONE)
            if (song != null) {
                setImageViewResource(R.id.heart, if (song.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart)
                setOnClickPendingIntent(R.id.heart, Actions.pending(context, Actions.FAVORITE, song.id))
            }
            setOnClickPendingIntent(
                R.id.body,
                PendingIntent.getActivity(
                    context, 20, MainActivity.intent(context, MainActivity.PAGE_HISTORY), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }
    }
}

/**
 * An invisible stop on the way from the lock screen to somewhere else: asks for the fingerprint or PIN
 * first, then opens the song. Without it the music app would open unseen behind the lock screen.
 *
 * Other apps can't start it. That is also why searches from a shortcut or a tile come through here.
 */
class OpenActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return go()
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = go()
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
        })
    }

    private fun go() {
        if (intent.action == SEARCH) {
            songGlow.searchWanted = true
            startActivity(MainActivity.intent(this, MainActivity.PAGE_LISTEN))
            return finish()
        }
        val song = songGlow.history.song(intent.getLongExtra(SONG, 0))
        if (song != null) {
            if (intent.action == PLAY) MusicApps.open(this, song, MusicApps.chosen(this, songGlow.prefs.musicApp)?.packageName)
            else startActivity(MainActivity.intent(this, MainActivity.PAGE_SONG).putExtra(MainActivity.EXTRA_SONG, song.id))
        }
        finish()
    }

    companion object {
        private const val PLAY = "dev.earshot.PLAY"
        private const val SHOW = "dev.earshot.SHOW"
        /** Also in shortcuts.xml. */
        private const val SEARCH = "dev.earshot.SEARCH"
        private const val SONG = "song"

        private fun intent(context: Context, action: String, song: Song) = Intent(context, OpenActivity::class.java)
            .setAction(action).putExtra(SONG, song.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

        fun search(context: Context) = Intent(context, OpenActivity::class.java).setAction(SEARCH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        fun pendingSearch(context: Context): PendingIntent = PendingIntent.getActivity(context, 0, search(context), PendingIntent.FLAG_IMMUTABLE)

        fun playSong(context: Context, song: Song) = context.startActivity(intent(context, PLAY, song))
        fun showSong(context: Context, song: Song) = context.startActivity(intent(context, SHOW, song))
    }
}
