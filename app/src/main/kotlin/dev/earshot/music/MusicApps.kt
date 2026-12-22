package dev.earshot.music

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.MediaStore
import dev.earshot.data.Song

/** A music app on this phone that a song can be opened in. */
data class MusicApp(val packageName: String, val name: String)

/** Finds the installed music apps and opens songs in them. */
object MusicApps {
    /** Apps we know how to send straight to a song or a search. Order is the order they are offered in. */
    private val LINKS: Map<String, (Song, String) -> String> = linkedMapOf(
        "com.spotify.music" to { _, q -> "spotify:search:$q" },
        "com.google.android.apps.youtube.music" to { _, q -> "https://music.youtube.com/search?q=$q" },
        "com.apple.android.music" to { s, q ->
            s.appleId?.let { "https://music.apple.com/us/song/$it" } ?: "https://music.apple.com/us/search?term=$q"
        },
        "com.amazon.mp3" to { _, q -> "https://music.amazon.com/search/$q" },
        "com.aspiro.tidal" to { _, q -> "https://tidal.com/search?q=$q" },
        "deezer.android.app" to { _, q -> "deezer://www.deezer.com/search/$q" },
        "com.qobuz.music" to { _, q -> "https://open.qobuz.com/search?q=$q" },
        "com.soundcloud.android" to { _, q -> "https://soundcloud.com/search?q=$q" },
        "com.pandora.android" to { _, q -> "https://www.pandora.com/search/$q/all" },
        "com.google.android.youtube" to { _, q -> "https://www.youtube.com/results?search_query=$q" },
    )

    /** Players that only take the standard "play this song" request. */
    private fun playRequest(song: Song) = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
        putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio")
        putExtra(MediaStore.EXTRA_MEDIA_TITLE, song.title)
        putExtra(MediaStore.EXTRA_MEDIA_ARTIST, song.artist)
        song.album?.let { putExtra(MediaStore.EXTRA_MEDIA_ALBUM, it) }
        putExtra(SearchManager.QUERY, "${song.title} ${song.artist}")
    }

    fun installed(context: Context): List<MusicApp> {
        val pm = context.packageManager
        val extra = pm.queryIntentActivities(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH), 0).map { it.activityInfo.packageName }
        return (LINKS.keys + extra).distinct().mapNotNull { name ->
            val info = runCatching { pm.getApplicationInfo(name, 0) }.getOrNull() ?: return@mapNotNull null
            if (!info.enabled || pm.getLaunchIntentForPackage(name) == null) return@mapNotNull null
            MusicApp(name, pm.getApplicationLabel(info).toString())
        }
    }

    /** Whether [packageName] plays songs, as opposed to videos, podcasts or calls. */
    fun isMusicPlayer(context: Context, packageName: String): Boolean {
        if (packageName == "com.google.android.youtube") return false
        if (packageName in LINKS) return true
        val info = runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.getOrNull() ?: return false
        return info.category == ApplicationInfo.CATEGORY_AUDIO
    }

    fun icon(context: Context, packageName: String): Drawable? =
        runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()

    /** The chosen app if it is still installed, else the first one found. */
    fun chosen(context: Context, preferred: String): MusicApp? {
        val apps = installed(context)
        return apps.firstOrNull { it.packageName == preferred } ?: apps.firstOrNull()
    }

    /** Opens [song] in [packageName]. Falls back to the app's own "play this" support, then to the web. */
    fun open(context: Context, song: Song, packageName: String?): Boolean {
        val query = Uri.encode("${song.title} ${song.artist}")
        val tries = ArrayList<Intent>()
        if (packageName != null) {
            LINKS[packageName]?.let { link -> tries += Intent(Intent.ACTION_VIEW, Uri.parse(link(song, query))).setPackage(packageName) }
            tries += playRequest(song).setPackage(packageName)
            context.packageManager.getLaunchIntentForPackage(packageName)?.let { tries += it }
        }
        tries += Intent(Intent.ACTION_VIEW, Uri.parse(song.shareUrl ?: "https://music.youtube.com/search?q=$query"))
        for (intent in tries) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        return false
    }

    fun share(context: Context, song: Song) {
        val link = song.shareUrl ?: song.appleId?.let { "https://song.link/i/$it" }
        val text = "${song.title} by ${song.artist}" + if (link != null) "\n$link" else ""
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
