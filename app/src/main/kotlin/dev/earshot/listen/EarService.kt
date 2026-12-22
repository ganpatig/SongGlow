package dev.earshot.listen

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import dev.earshot.songGlow
import dev.earshot.surface.LockLine

/**
 * What keeps SongGlow going. Android lets an accessibility service use the microphone in the background, starts it by
 * itself after a reboot, and allows it to draw on the lock screen and the Always On Display. Nothing else can do the last.
 *
 * It asks for as little as possible: it cannot read the screen, see what is typed or tap on anything. All it is told is
 * which app's window is in front while the phone is locked, so the song can get out of the way.
 */
class EarService : AccessibilityService() {
    private var line: LockLine? = null

    override fun onServiceConnected() {
        running = true
        line = LockLine(this).apply { open() }
        songGlow.listener.attach()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) { line?.onWindow(event) }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        shutDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutDown()
        super.onDestroy()
    }

    private fun shutDown() {
        if (line == null) return
        running = false
        line?.close()
        line = null
        songGlow.listener.detach()
    }

    companion object {
        /** True while the system has us connected. */
        @Volatile var running = false
            private set

        /** Whether the person has switched the service on, even if it is not connected yet. */
        fun isOn(context: Context): Boolean {
            val me = ComponentName(context, EarService::class.java)
            val on = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return on.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
