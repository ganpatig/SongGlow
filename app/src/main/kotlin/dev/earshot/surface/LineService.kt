package dev.earshot.surface

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import dev.earshot.Edition
import dev.earshot.songGlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The way onto the lock screen and the Always On Display. Only an accessibility service may draw there. Each edition of the
 * app has its own: see [Edition.lineService].
 *
 * It asks for as little as possible: it cannot read the screen, see what is typed or tap on anything. All it is told is
 * which app's window is in front while the phone is locked, so the song can get out of the way.
 */
abstract class LineService : AccessibilityService() {
    private var line: LockLine? = null
    private var scope: CoroutineScope? = null

    override fun onServiceConnected() {
        close()
        _running.value = true
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { s ->
            s.launch {
                // Someone can switch this on in Android's settings before having read in the app what it is for. Until then it does nothing.
                val prefs = songGlow.prefs
                prefs.changes.first { prefs.agreedToDraw }
                line = LockLine(this@LineService).apply { open() }
            }
        }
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

    /** May be called more than once. */
    protected open fun shutDown() = close()

    private fun close() {
        _running.value = false
        scope?.cancel()
        scope = null
        line?.close()
        line = null
    }

    companion object {
        /** Whether the person has switched the service on, even if it is not connected yet. */
        fun isOn(context: Context): Boolean {
            val on = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return on.split(':').any { ComponentName.unflattenFromString(it) == name(context) }
        }

        fun name(context: Context) = ComponentName(context, Edition.lineService)

        private val _running = MutableStateFlow(false)
        /** Whether Android has it running. After "Stop" in its list of active apps it does not, although it is switched on. */
        val running = _running.asStateFlow()

        /**
         * Suspends until it is clear that Android has stopped the service for good: it takes a while to bring one back by itself.
         * Only switching it off and on again, or a restart of the phone, helps then.
         */
        suspend fun awaitStopped(context: Context) {
            delay((25_000 - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())).coerceAtLeast(0))
            running.first { !it && isOn(context) }
        }
    }
}
