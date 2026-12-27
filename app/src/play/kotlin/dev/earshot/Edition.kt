package dev.earshot

import android.content.Context
import android.content.Intent
import coil3.ComponentRegistry
import dev.earshot.data.Song
import dev.earshot.data.SongFacts
import dev.earshot.engine.SongLookup
import dev.earshot.listen.ListenService
import dev.earshot.listen.WakeActivity
import dev.earshot.surface.LineService
import dev.earshot.surface.LockScreenService
import dev.earshot.surface.OpenActivity
import dev.earshot.surface.Painting

/**
 * What sets the two editions of SongGlow apart. This is the one for Google Play:
 *
 *  - It listens the way Android means it to be done, in a foreground service for the microphone that is started from the
 *    app's own screen. The accessibility service only draws the song on the lock screen and the Always On Display.
 *  - It names the songs that are stored on the phone and looks nothing up. The only thing it goes online for is more songs.
 *  - It says what it is about to ask for, and why, on a page of its own first.
 */
object Edition {
    /** Whether a page of its own explains each thing and asks for it, before Android does. */
    const val EXPLAINS_FIRST = true
    /** Whether the app may ask Android to leave it alone. */
    const val ASKS_FOR_BATTERY = false

    const val PRIVACY_POLICY = "https://ganpatig.github.io/SongGlow/privacy/"

    val lineService: Class<out LineService> = LockScreenService::class.java

    fun lookup(app: SongGlow): SongLookup? = null
    fun facts(app: SongGlow): SongFacts? = null

    /** What the image loader needs to show the cover of [song]. Real ones would have to be looked up, so the phone paints them. */
    fun cover(song: Song): Any? = Painting(song.key)
    fun ComponentRegistry.Builder.addCovers() = add(Painting.Maker).add(Painting.Names)

    /** Other people's work that only this edition uses. */
    val licences = listOf("Coil" to "Shows the pictures. Coil Contributors. Apache 2.0", "Okio" to "Square, Inc. Apache 2.0")

    fun start(app: SongGlow) = Unit

    /** Takes up or ends listening by itself, now that the app is on the screen. */
    fun follow(context: Context) = ListenService.follow(context)

    /** Someone tapped to search or to get going again, from where the app may not use the microphone. */
    fun searchFrom(context: Context) = context.startActivity(
        if (context.songGlow.listener.needsTap) Intent(context, WakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        else OpenActivity.search(context)
    )
}
