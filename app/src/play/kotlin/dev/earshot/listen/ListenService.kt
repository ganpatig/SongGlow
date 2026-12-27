package dev.earshot.listen

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.earshot.MainActivity
import dev.earshot.R
import dev.earshot.songGlow

/**
 * What lets this edition listen while the phone is in a pocket: a foreground service for the microphone, which is Android's
 * own way of doing that. It starts once the person has agreed to it, only ever from a screen of this app, and Android lists
 * it among the active apps, with a button to stop it. The app may not post notifications, so this one stays in that list.
 */
class ListenService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(1, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: RuntimeException) {
            // Android had ended the app and now starts the service again by itself, but it gives the microphone only to an app
            // that is on the screen. The lock screen, the tile and the widget then say what to do: see Listener.needsTap.
            Log.i(TAG, "not allowed to listen from here: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        songGlow.listener.attach()
        return START_STICKY
    }

    override fun onDestroy() {
        songGlow.listener.detach()
        super.onDestroy()
    }

    private fun notice(): Notification {
        val channel = NotificationChannel("listening", getString(R.string.active_channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        return Notification.Builder(this, channel.id)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(getString(R.string.active_title))
            .setContentText(getString(R.string.active_text))
            .setContentIntent(PendingIntent.getActivity(this, 1, MainActivity.intent(this, MainActivity.PAGE_LISTEN), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    companion object {
        private const val TAG = "SongGlow"

        /** Starts or ends it, whichever the person wants. Android allows the start only while the app is on the screen. */
        fun follow(context: Context) {
            val listener = context.songGlow.listener
            val service = Intent(context, ListenService::class.java)
            if (!listener.wanted) { context.stopService(service); return }
            if (listener.attached) return
            try { context.startService(service) } catch (e: IllegalStateException) { Log.i(TAG, "not on the screen: ${e.message}") }
        }
    }
}

/**
 * Where a tap on "Tap to start listening again" leads on the lock screen: nothing to be seen, but for this moment the app is
 * on the screen, which is all that [ListenService] needs to start.
 */
class WakeActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var since = 0L

    override fun onResume() {
        super.onResume()
        since = SystemClock.elapsedRealtime()
        ListenService.follow(this)
        look()
    }

    private fun look() {
        val listener = songGlow.listener
        if (listener.attached) listener.search()
        else if (SystemClock.elapsedRealtime() - since < 3000) { main.postDelayed(::look, 50); return }
        finish()
    }

    override fun onPause() {
        main.removeCallbacksAndMessages(null)
        super.onPause()
    }
}
