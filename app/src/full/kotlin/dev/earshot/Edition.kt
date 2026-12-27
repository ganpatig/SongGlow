package dev.earshot

import android.app.NotificationManager
import android.content.Context
import coil3.ComponentRegistry
import dev.earshot.data.AppleCatalog
import dev.earshot.data.Song
import dev.earshot.data.SongFacts
import dev.earshot.engine.CloudLookup
import dev.earshot.engine.SongLookup
import dev.earshot.listen.EarService
import dev.earshot.surface.LineService
import dev.earshot.surface.OpenActivity

/**
 * What sets the two editions of SongGlow apart. This is the one from GitHub, which has everything. The one for Google Play
 * is in src/play and keeps to the rules of that store: there an accessibility service must not be what provides the
 * microphone, and songs must not be looked up with a service that never agreed to it.
 */
object Edition {
    /** Whether a page of its own explains each thing and asks for it, before Android does. */
    const val EXPLAINS_FIRST = false
    /** Whether the app may ask Android to leave it alone. */
    const val ASKS_FOR_BATTERY = true

    val lineService: Class<out LineService> = EarService::class.java

    fun lookup(app: SongGlow): SongLookup? = CloudLookup(country = app::country)
    fun facts(app: SongGlow): SongFacts? = AppleCatalog(app.history, app::country)

    /** What the image loader needs to show the cover of [song], or null until there is one. */
    fun cover(song: Song): Any? = song.artUrl
    fun ComponentRegistry.Builder.addCovers() = this

    /** Other people's work that only this edition uses. */
    val licences = listOf("Coil" to "Loads artwork. Coil Contributors. Apache 2.0", "OkHttp and Okio" to "Square, Inc. Apache 2.0")

    fun start(app: SongGlow) {
        // Up to version 1.2 there were notifications. This takes away what an update may have left behind.
        with(app.getSystemService(NotificationManager::class.java)) { cancelAll(); notificationChannels.forEach { deleteNotificationChannel(it.id) } }
    }

    /** Takes up or ends listening by itself, now that the app is on the screen. Here [EarService] sees to that. */
    fun follow(context: Context) = Unit

    /** Someone tapped to search or to get going again, from where the app may not use the microphone. */
    fun searchFrom(context: Context) = context.startActivity(OpenActivity.search(context))
}
