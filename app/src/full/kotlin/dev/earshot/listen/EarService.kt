package dev.earshot.listen

import dev.earshot.songGlow
import dev.earshot.surface.LineService

/**
 * What keeps SongGlow going. Android lets an accessibility service use the microphone in the background, starts it by
 * itself after a reboot, and allows it to draw on the lock screen and the Always On Display. Nothing else can do the last.
 */
class EarService : LineService() {
    override fun onServiceConnected() {
        songGlow.listener.attach()
        super.onServiceConnected()
    }

    override fun shutDown() {
        super.shutDown()
        songGlow.listener.detach()
    }
}
